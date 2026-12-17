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

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.NonNull;
import sootup.core.signatures.FieldSignature;
import sootup.core.types.ClassType;
import sootup.spark.PAGEdge.EdgeType;
import sootup.spark.node.AllocationNode;
import sootup.spark.node.InstanceFieldRefNode;
import sootup.spark.node.Node;
import sootup.spark.node.SyntheticClassType;
import sootup.spark.node.ValueToNodeConversionVisitor;

/**
 * The points-to sets of a {@link PAG} that grows. On-the-fly call graph construction needs them to
 * resolve virtual call sites. Edges are fed in via {@link #addEdge(Node, Node)} as the PAG grows;
 * {@link #propagate()} brings the points-to sets and the heap up to date with them.
 *
 * <p>This class translates between the nodes of the PAG and the numbers of the {@link
 * ConstraintSolver}, which does the work.
 */
public class IncrementalPointsToAnalysis {

  private static final int NONE = -1;

  private final PAG pag;
  private final ConstraintSolver solver;

  /**
   * By the number of a node in the PAG: the object of an allocation node, otherwise the node in the
   * solver; or {@link #NONE}
   */
  private int[] solverNumbers = new int[1024];

  /** The allocation nodes by the number of their object */
  private AllocationNode[] objectNodes = new AllocationNode[1024];

  private final Map<FieldSignature, Integer> fieldNumbers = new HashMap<>();

  /** The variables that stand for an object that is stored directly into a field, by object */
  private final Map<Integer, Integer> constantNodes = new HashMap<>();

  public IncrementalPointsToAnalysis(@NonNull PAG pag) {
    this(pag, TypeFilter.NONE);
  }

  IncrementalPointsToAnalysis(@NonNull PAG pag, @NonNull TypeFilter typeFilter) {
    this.pag = pag;
    this.solver = new ConstraintSolver(typeFilter);
    Arrays.fill(solverNumbers, NONE);
  }

  public PAG getPag() {
    return pag;
  }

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
      case ALLOCATION -> solver.addObject(solverNode(target), object(source));
      case ASSIGNMENT -> solver.addCopy(solverNode(source), solverNode(target));
      case STORE -> {
        InstanceFieldRefNode ref = (InstanceFieldRefNode) pag.node(target);
        int stored =
            pag.node(source) instanceof AllocationNode
                ? constantNode(object(source))
                : solverNode(source);
        solver.addStore(solverNode(pag.numberOf(ref.getBase())), field(ref.getField()), stored);
      }
      case LOAD -> {
        InstanceFieldRefNode ref = (InstanceFieldRefNode) pag.node(source);
        solver.addLoad(
            solverNode(pag.numberOf(ref.getBase())), field(ref.getField()), solverNode(target));
      }
      case RECEIVER -> {
        // passes on no objects by itself, see addReceiverEdge
      }
    }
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

  /** The objects that the node points to now; later changes do not affect the returned set */
  public Set<AllocationNode> reachingObjects(@NonNull Node n) {
    if (n instanceof AllocationNode a) {
      return Collections.singleton(a);
    }
    return view(pointsTo(n).copy());
  }

  /**
   * The points-to sets as they are now, of all nodes that point to an object. Nodes that the solver
   * has merged, as they are in a cycle of assignments, share one set.
   */
  public Map<Node, Set<AllocationNode>> getPointsTo() {
    Map<Node, Set<AllocationNode>> result = new LinkedHashMap<>();
    Map<Integer, Set<AllocationNode>> shared = new HashMap<>();
    for (int i = 0; i < pag.nodeCount(); i++) {
      Node node = pag.node(i);
      if (node instanceof AllocationNode
          || node instanceof InstanceFieldRefNode
          || i >= solverNumbers.length
          || solverNumbers[i] == NONE) {
        continue;
      }
      ObjectSet objects = solver.pointsTo(solverNumbers[i]);
      if (!objects.isEmpty()) {
        result.put(
            node, shared.computeIfAbsent(solver.find(solverNumbers[i]), k -> view(objects.copy())));
      }
    }
    return Collections.unmodifiableMap(result);
  }

  /** The points-to sets of the fields of all objects as they are now */
  public Map<HeapKey, Set<AllocationNode>> getHeap() {
    Map<Integer, FieldSignature> fields = new HashMap<>();
    fieldNumbers.forEach((field, number) -> fields.put(number, field));
    Map<HeapKey, Set<AllocationNode>> result = new HashMap<>();
    solver.forEachCell(
        (object, field, cell) -> {
          ObjectSet objects = solver.pointsTo(cell);
          if (!objects.isEmpty()) {
            result.put(new HeapKey(objectNodes[object], fields.get(field)), view(objects.copy()));
          }
        });
    return Collections.unmodifiableMap(result);
  }

  // ---- for the on-the-fly call graph and the queries ----

  /** The numbered objects that the node points to; must not be changed */
  @NonNull ObjectSet pointsTo(@NonNull Node node) {
    int number = pag.numberIfPresent(node);
    if (number < 0 || number >= solverNumbers.length || solverNumbers[number] == NONE) {
      return new ObjectSet();
    }
    return solver.pointsTo(solverNumbers[number]);
  }

  /** The numbered objects that the field of the objects points to */
  @NonNull ObjectSet pointsTo(@NonNull ObjectSet objects, @NonNull FieldSignature field) {
    ObjectSet result = new ObjectSet();
    Integer fieldNumber = fieldNumbers.get(field);
    if (fieldNumber != null) {
      for (int o = objects.next(0); o >= 0; o = objects.next(o + 1)) {
        int cell = solver.cellIfPresent(o, fieldNumber);
        if (cell >= 0) {
          result.addAll(solver.pointsTo(cell));
        }
      }
    }
    return result;
  }

  /** Whether the field of the object {@code base} points to the object {@code object} */
  boolean fieldPointsTo(int base, @NonNull FieldSignature field, int object) {
    Integer fieldNumber = fieldNumbers.get(field);
    int cell = fieldNumber == null ? NONE : solver.cellIfPresent(base, fieldNumber);
    return cell >= 0 && solver.pointsTo(cell).contains(object);
  }

  @NonNull Set<AllocationNode> view(@NonNull ObjectSet objects) {
    return new ObjectSetView(objects, this);
  }

  void addObjects(@NonNull Node node, @NonNull ObjectSet objects) {
    solver.addObjects(solverNode(pag.numberOf(node)), objects);
  }

  /** Reports the objects that the receiver points to with {@link #reportReceivers} */
  void addCallSite(@NonNull Node receiver, int site) {
    solver.addCallSite(solverNode(pag.numberOf(receiver)), site);
  }

  /** Reports the objects that are new at the receivers of call sites since the last time */
  void reportReceivers(ConstraintSolver.@NonNull ReceiverHandler handler) {
    solver.reportReceivers(handler);
  }

  /** The number of the type of the object; equal types have equal numbers */
  int typeNumberOf(int object) {
    return solver.objects().typeNumberOf(object);
  }

  @NonNull AllocationNode objectNode(int object) {
    return objectNodes[object];
  }

  /** The number of the object, or -1 if it is unknown */
  int objectIfPresent(@NonNull AllocationNode node) {
    int number = pag.numberIfPresent(node);
    return number < 0 || number >= solverNumbers.length ? NONE : solverNumbers[number];
  }

  // ---- numbers ----

  private int solverNode(int number) {
    ensureNumber(number);
    if (solverNumbers[number] == NONE) {
      solverNumbers[number] = solver.newNode(pag.node(number).getType());
    }
    return solverNumbers[number];
  }

  private int object(int number) {
    ensureNumber(number);
    if (solverNumbers[number] == NONE) {
      AllocationNode node = (AllocationNode) pag.node(number);
      int object =
          solver
              .objects()
              .newObject(
                  node.getType(),
                  node.getType() instanceof ClassType type
                      && type.getFullyQualifiedName().equals("java.lang.String"));
      if (object >= objectNodes.length) {
        objectNodes = Arrays.copyOf(objectNodes, Math.max(object + 1, objectNodes.length * 2));
      }
      objectNodes[object] = node;
      solverNumbers[number] = object;
    }
    return solverNumbers[number];
  }

  private void ensureNumber(int number) {
    if (number >= solverNumbers.length) {
      int length = solverNumbers.length;
      solverNumbers = Arrays.copyOf(solverNumbers, Math.max(number + 1, length * 2));
      Arrays.fill(solverNumbers, length, solverNumbers.length, NONE);
    }
  }

  private int constantNode(int object) {
    return constantNodes.computeIfAbsent(
        object,
        o -> {
          int node = solver.newNode(objectNodes[o].getType());
          solver.addObject(node, o);
          return node;
        });
  }

  private int field(FieldSignature field) {
    return fieldNumbers.computeIfAbsent(
        field,
        f -> {
          if (f.getDeclClassType().equals(SyntheticClassType.GLOBAL)
              && f.getName().equals(ValueToNodeConversionVisitor.ARRAY_ELEMENT_FIELD_NAME)) {
            solver.setArrayElementField(fieldNumbers.size());
          }
          return fieldNumbers.size();
        });
  }

  public record HeapKey(AllocationNode obj, FieldSignature field) {
    public HeapKey {
      Objects.requireNonNull(obj);
      Objects.requireNonNull(field);
    }
  }
}
