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

import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.NonNull;
import sootup.core.signatures.FieldSignature;
import sootup.spark.IncrementalPointsToAnalysis.HeapKey;
import sootup.spark.node.AllocationNode;
import sootup.spark.node.InstanceFieldRefNode;
import sootup.spark.node.Node;

/**
 * The query side of the points-to analysis: what the nodes of the {@link PAG} point to, as sets of
 * allocation nodes. The sets are views of the solver's bit sets; they reflect the state of the
 * solver when they are read, and are complete once it has propagated all edges. The numbers of the
 * solver are only used within this package, e.g. by {@link FlowExplainer}.
 */
final class PointsToSolution {

  private final PAG pag;
  private final ConstraintSolver solver;
  private final NodeNumbering numbers;

  PointsToSolution(
      @NonNull PAG pag, @NonNull ConstraintSolver solver, @NonNull NodeNumbering numbers) {
    this.pag = pag;
    this.solver = solver;
    this.numbers = numbers;
  }

  @NonNull PAG getPag() {
    return pag;
  }

  // ---- queries on nodes ----

  /**
   * The objects that the node points to: an allocation node points to itself, a field reference
   * {@code b.f} to what the field of the objects of {@code b} points to.
   */
  @NonNull Set<AllocationNode> objectsOf(@NonNull Node node) {
    if (node instanceof AllocationNode allocation) {
      return Collections.singleton(allocation);
    }
    return view(pointsTo(node));
  }

  /** The objects that the field of the objects of the node points to, e.g. elements of arrays */
  @NonNull Set<AllocationNode> objectsOf(@NonNull Node base, @NonNull FieldSignature field) {
    return view(fieldPointsTo(pointsTo(base), field));
  }

  /** The objects that the field of the given objects points to */
  @NonNull Set<AllocationNode> objectsOf(
      @NonNull Set<AllocationNode> objects, @NonNull FieldSignature field) {
    ObjectSet numbered = new ObjectSet();
    for (AllocationNode o : objects) {
      int object = numbers.objectIfPresent(o);
      if (object >= 0) {
        numbered.add(object);
      }
    }
    return view(fieldPointsTo(numbered, field));
  }

  /**
   * The nodes of the PAG other than the given one that may point to an object that it points to.
   * The sets are compared as bit sets.
   */
  @NonNull Set<Node> aliases(@NonNull Node node) {
    ObjectSet targets = pointsTo(node);
    if (targets.isEmpty()) {
      return Collections.emptySet();
    }
    Set<Node> result = new LinkedHashSet<>();
    for (int i = 0; i < pag.nodeCount(); i++) {
      Node candidate = pag.node(i);
      if (!candidate.equals(node) && targets.intersects(pointsTo(candidate))) {
        result.add(candidate);
      }
    }
    return Collections.unmodifiableSet(result);
  }

  /**
   * The points-to sets as they are now, of all nodes that point to an object, except allocation
   * nodes and field references. Nodes that the solver has merged, as they are in a cycle of
   * assignments, share one set.
   */
  @NonNull Map<Node, Set<AllocationNode>> getPointsTo() {
    Map<Node, Set<AllocationNode>> result = new LinkedHashMap<>();
    Map<Integer, Set<AllocationNode>> shared = new HashMap<>();
    for (int i = 0; i < pag.nodeCount(); i++) {
      int set = numbers.setIfPresent(i);
      if (set == NodeNumbering.NONE || pag.node(i) instanceof InstanceFieldRefNode) {
        continue;
      }
      ObjectSet objects = solver.pointsTo(set);
      if (!objects.isEmpty()) {
        result.put(
            pag.node(i), shared.computeIfAbsent(solver.find(set), k -> view(objects.copy())));
      }
    }
    return Collections.unmodifiableMap(result);
  }

  /** The points-to sets of the fields of all objects as they are now */
  @NonNull Map<HeapKey, Set<AllocationNode>> getHeap() {
    Map<HeapKey, Set<AllocationNode>> result = new HashMap<>();
    solver.forEachCell(
        (object, field, cell) -> {
          ObjectSet objects = solver.pointsTo(cell);
          if (!objects.isEmpty()) {
            result.put(
                new HeapKey(numbers.objectNode(object), numbers.fieldSignature(field)),
                view(objects.copy()));
          }
        });
    return Collections.unmodifiableMap(result);
  }

  // ---- numbers, within the package ----

  /**
   * The numbered objects that the node points to; must not be changed. A field reference {@code
   * b.f} points to what the field of the objects of {@code b} points to; an allocation node points
   * to itself.
   */
  @NonNull ObjectSet pointsTo(@NonNull Node node) {
    if (node instanceof AllocationNode allocation) {
      ObjectSet single = new ObjectSet();
      int object = numbers.objectIfPresent(allocation);
      if (object >= 0) {
        single.add(object);
      }
      return single;
    }
    if (node instanceof InstanceFieldRefNode ref) {
      return fieldPointsTo(pointsTo(ref.getBase()), ref.getField());
    }
    int set = numbers.setIfPresent(node);
    return set == NodeNumbering.NONE ? new ObjectSet() : solver.pointsTo(set);
  }

  /** The numbered objects that the field of the numbered objects points to */
  @NonNull ObjectSet fieldPointsTo(@NonNull ObjectSet objects, @NonNull FieldSignature field) {
    ObjectSet result = new ObjectSet();
    int fieldNumber = numbers.fieldIfPresent(field);
    if (fieldNumber != NodeNumbering.NONE) {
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
    int fieldNumber = numbers.fieldIfPresent(field);
    int cell = fieldNumber == NodeNumbering.NONE ? -1 : solver.cellIfPresent(base, fieldNumber);
    return cell >= 0 && solver.pointsTo(cell).contains(object);
  }

  /** The object of the allocation node, or {@link NodeNumbering#NONE} if it has none */
  int objectIfPresent(@NonNull AllocationNode node) {
    return numbers.objectIfPresent(node);
  }

  /** The allocation node of the object */
  @NonNull AllocationNode objectNode(int object) {
    return numbers.objectNode(object);
  }

  /** The numbered objects as a set of allocation nodes, which reflects later changes of them */
  @NonNull Set<AllocationNode> view(@NonNull ObjectSet objects) {
    return new ObjectSetView(objects, numbers);
  }
}
