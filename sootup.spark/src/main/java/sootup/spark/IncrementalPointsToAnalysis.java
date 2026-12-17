package sootup.spark;

/*-
 * #%L
 * SootUp
 * %%
 * Copyright (C) 2002-2026 Ondrej Lhotak, Kadiray Karakaya and others
 * %%
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as
 * published by the Free Software Foundation, either version 2.1 of the
 * License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Lesser Public License for more details.
 *
 * You should have received a copy of the GNU General Lesser Public
 * License along with this program.  If not, see
 * <http://www.gnu.org/licenses/lgpl-2.1.html>.
 * #L%
 */

import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.NonNull;
import sootup.core.signatures.FieldSignature;
import sootup.spark.PAGEdge.EdgeType;
import sootup.spark.node.AllocationNode;
import sootup.spark.node.InstanceFieldRefNode;
import sootup.spark.node.Node;

/**
 * The points-to sets of a {@link PAG} that grows. On-the-fly call graph construction needs them to
 * resolve virtual call sites. Edges are fed in via {@link #addEdge(Node, Node)} as the PAG grows;
 * {@link #propagate()} brings the points-to sets and the heap up to date with them.
 *
 * <p>This class is the building side: it turns edges into constraints of the {@link
 * ConstraintSolver}, which does the work, with the numbers of {@link NodeNumbering}. The query side
 * is {@link #solution()}.
 */
public class IncrementalPointsToAnalysis {

  private final PAG pag;
  private final ConstraintSolver solver;
  private final NodeNumbering numbers;
  private final PointsToSolution solution;

  public IncrementalPointsToAnalysis(@NonNull PAG pag) {
    this(pag, TypeFilter.NONE);
  }

  IncrementalPointsToAnalysis(@NonNull PAG pag, @NonNull TypeFilter typeFilter) {
    this.pag = pag;
    this.solver = new ConstraintSolver(typeFilter);
    this.numbers = new NodeNumbering(pag, solver);
    this.solution = new PointsToSolution(pag, solver, numbers);
  }

  public PAG getPag() {
    return pag;
  }

  /** What the nodes point to */
  @NonNull PointsToSolution solution() {
    return solution;
  }

  // ---- building ----

  /**
   * Adds an edge to the underlying PAG. Its effect on the points-to sets and the heap is complete
   * after the next {@link #propagate()}.
   *
   * @return whether the edge is new; an edge the PAG already has changes nothing
   */
  public boolean addEdge(@NonNull Node src, @NonNull Node tgt) {
    EdgeType type = PAG.edgeType(src, tgt);
    return type != null && addEdge(pag.numberOf(src), pag.numberOf(tgt), type);
  }

  /**
   * Adds the edge from the receiver of a virtual call to {@code this} of a target to the PAG, as a
   * {@link EdgeType#RECEIVER} edge: no objects flow along it, as the receiver can point to objects
   * that run other methods. The objects that run the target are added with {@link #addObjects}.
   */
  void addReceiverEdge(@NonNull Node receiver, @NonNull Node thisNode) {
    addEdge(pag.numberOf(receiver), pag.numberOf(thisNode), EdgeType.RECEIVER);
  }

  /**
   * Adds the edge to the PAG, and the constraints of the edges that the PAG added, or that became
   * assignments: with {@code simpleEdgesBidirectional}, the PAG adds the reverse of an assignment
   * as well.
   */
  private boolean addEdge(int source, int target, EdgeType type) {
    int added = pag.addEdge(source, target, type);
    if ((added & PAG.FORWARD) != 0) {
      addConstraint(source, target);
    }
    if ((added & PAG.BACKWARD) != 0) {
      addConstraint(target, source);
    }
    return added != 0;
  }

  /** Adds the constraint of the edge of the PAG to the solver */
  private void addConstraint(int source, int target) {
    switch (pag.edgeType(source, target)) {
      case ALLOCATION -> solver.addObject(numbers.set(target), numbers.object(source));
      case ASSIGNMENT -> solver.addCopy(numbers.set(source), numbers.set(target));
      case STORE -> {
        InstanceFieldRefNode ref = (InstanceFieldRefNode) pag.node(target);
        int stored =
            pag.node(source) instanceof AllocationNode
                ? numbers.setOfObject(numbers.object(source))
                : numbers.set(source);
        solver.addStore(base(ref), numbers.field(ref.getField()), stored);
      }
      case LOAD -> {
        InstanceFieldRefNode ref = (InstanceFieldRefNode) pag.node(source);
        solver.addLoad(base(ref), numbers.field(ref.getField()), numbers.set(target));
      }
      case RECEIVER -> {
        // passes on no objects by itself, see addReceiverEdge
      }
    }
  }

  /** The set of the base of the field reference */
  private int base(InstanceFieldRefNode ref) {
    return numbers.set(pag.numberOf(ref.getBase()));
  }

  /** Brings the points-to sets and the heap up to date with the edges added so far */
  public void propagate() {
    solver.propagate();
  }

  /**
   * Propagates the points-to sets of each cycle of assignments only once from now on. Propagation
   * does this on its own, but not for the first objects.
   */
  void mergeCycles() {
    solver.mergeCycles();
  }

  /** Adds the objects to the points-to set of the node, as far as its type allows */
  void addObjects(@NonNull Node node, @NonNull ObjectSet objects) {
    solver.addObjects(numbers.set(pag.numberOf(node)), objects);
  }

  /** Reports the objects that the receiver points to with {@link #reportReceivers} */
  void addCallSite(@NonNull Node receiver, int site) {
    solver.addCallSite(numbers.set(pag.numberOf(receiver)), site);
  }

  /** Reports the objects that are new at the receivers of call sites since the last time */
  void reportReceivers(ConstraintSolver.@NonNull ReceiverHandler handler) {
    solver.reportReceivers(handler);
  }

  /** The number of the type of the object; equal types have equal numbers */
  int typeNumberOf(int object) {
    return solver.objects().typeNumberOf(object);
  }

  /** The allocation node of the object */
  @NonNull AllocationNode objectNode(int object) {
    return numbers.objectNode(object);
  }

  // ---- queries, see PointsToSolution ----

  /** The objects that the node points to now; later changes do not affect the returned set */
  public Set<AllocationNode> reachingObjects(@NonNull Node n) {
    if (n instanceof AllocationNode a) {
      return Set.of(a);
    }
    return solution.view(solution.pointsTo(n).copy());
  }

  /**
   * The points-to sets as they are now, of all nodes that point to an object. Nodes that the solver
   * has merged, as they are in a cycle of assignments, share one set.
   */
  public Map<Node, Set<AllocationNode>> getPointsTo() {
    return solution.getPointsTo();
  }

  /** The points-to sets of the fields of all objects as they are now */
  public Map<HeapKey, Set<AllocationNode>> getHeap() {
    return solution.getHeap();
  }

  public record HeapKey(AllocationNode obj, FieldSignature field) {
    public HeapKey {
      Objects.requireNonNull(obj);
      Objects.requireNonNull(field);
    }
  }
}
