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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.NonNull;
import sootup.core.signatures.FieldSignature;
import sootup.core.types.ClassType;
import sootup.spark.node.AllocationNode;
import sootup.spark.node.Node;
import sootup.spark.node.SyntheticClassType;
import sootup.spark.node.ValueToNodeConversionVisitor;

/**
 * Translates between the nodes of the {@link PAG} and the numbers of the {@link ConstraintSolver}.
 * The PAG numbers its nodes; the solver knows two other kinds of numbers, which must not be mixed
 * up:
 *
 * <ul>
 *   <li>An <i>object</i> is the number of an {@link AllocationNode}: its position in the bit sets
 *       of {@link ObjectSet}.
 *   <li>A <i>set</i> is the number of a node of the solver, which has a points-to set: one for each
 *       other node of the PAG, such as a variable, and one for each object that is stored directly
 *       into a field.
 * </ul>
 *
 * Hence there is one array for each, and the methods say which kind they take and return. Fields
 * are numbered as well. Numbers are created when they are first asked for.
 */
final class NodeNumbering {

  /** Stands for "no number" in the arrays */
  static final int NONE = -1;

  /** The initial length of the arrays */
  private static final int INITIAL_CAPACITY = 1024;

  private final PAG pag;
  private final ConstraintSolver solver;

  /** By the number of an allocation node in the PAG: its object, or {@link #NONE} */
  private int[] objectOfNode = filled(INITIAL_CAPACITY);

  /** By the number of any other node in the PAG: its set, or {@link #NONE} */
  private int[] setOfNode = filled(INITIAL_CAPACITY);

  /** The allocation nodes by their object */
  private AllocationNode[] nodeOfObject = new AllocationNode[INITIAL_CAPACITY];

  /** By object: the set that holds only this object, or {@link #NONE}, see {@link #setOfObject} */
  private int[] setOfObject = filled(INITIAL_CAPACITY);

  private final Map<FieldSignature, Integer> fieldNumbers = new HashMap<>();

  /** The fields by their number */
  private final List<FieldSignature> fields = new ArrayList<>();

  NodeNumbering(@NonNull PAG pag, @NonNull ConstraintSolver solver) {
    this.pag = pag;
    this.solver = solver;
  }

  // ---- objects ----

  /**
   * The object of the allocation node with the given number in the PAG, which is created if it has
   * none yet. Strings are grouped together, see {@link ObjectNumbering#newObject}.
   *
   * @throws IllegalArgumentException if the node is no allocation node
   */
  int object(int pagNumber) {
    if (!(pag.node(pagNumber) instanceof AllocationNode node)) {
      throw new IllegalArgumentException(pag.node(pagNumber) + " is no allocation node");
    }
    objectOfNode = ensure(objectOfNode, pagNumber);
    if (objectOfNode[pagNumber] == NONE) {
      int object =
          solver
              .objects()
              .newObject(
                  node.getType(),
                  node.getType() instanceof ClassType type
                      && type.getFullyQualifiedName().equals("java.lang.String"));
      if (object >= nodeOfObject.length) {
        nodeOfObject = Arrays.copyOf(nodeOfObject, Math.max(object + 1, nodeOfObject.length * 2));
      }
      nodeOfObject[object] = node;
      objectOfNode[pagNumber] = object;
    }
    return objectOfNode[pagNumber];
  }

  /** The object of the allocation node, or {@link #NONE} if it has none */
  int objectIfPresent(@NonNull AllocationNode node) {
    int number = pag.numberIfPresent(node);
    return number < 0 || number >= objectOfNode.length ? NONE : objectOfNode[number];
  }

  /** The allocation node of the object */
  @NonNull AllocationNode objectNode(int object) {
    return nodeOfObject[object];
  }

  // ---- sets ----

  /**
   * The set of the node with the given number in the PAG, which is created if it has none yet. It
   * is filtered by the declared type of the node.
   *
   * @throws IllegalArgumentException if the node is an allocation node, which is an object
   */
  int set(int pagNumber) {
    Node node = pag.node(pagNumber);
    if (node instanceof AllocationNode) {
      throw new IllegalArgumentException(node + " is an object, not a set");
    }
    setOfNode = ensure(setOfNode, pagNumber);
    if (setOfNode[pagNumber] == NONE) {
      setOfNode[pagNumber] = solver.newNode(node.getType());
    }
    return setOfNode[pagNumber];
  }

  /** The set of the node, or {@link #NONE} if it has none, e.g. as it is an allocation node */
  int setIfPresent(@NonNull Node node) {
    return setIfPresent(pag.numberIfPresent(node));
  }

  /** The set of the node with the given number in the PAG, or {@link #NONE} if it has none */
  int setIfPresent(int pagNumber) {
    return pagNumber < 0 || pagNumber >= setOfNode.length ? NONE : setOfNode[pagNumber];
  }

  /**
   * The set that holds only the object, which is created if there is none yet. A store {@code x.f =
   * "constant"} stores the object directly, without a variable; this set takes the place of the
   * variable.
   */
  int setOfObject(int object) {
    setOfObject = ensure(setOfObject, object);
    if (setOfObject[object] == NONE) {
      int set = solver.newNode(nodeOfObject[object].getType());
      solver.addObject(set, object);
      setOfObject[object] = set;
    }
    return setOfObject[object];
  }

  // ---- fields ----

  /**
   * The number of the field, which is created if it has none yet. The solver learns which field
   * stands for the elements of arrays.
   */
  int field(@NonNull FieldSignature field) {
    Integer number = fieldNumbers.get(field);
    if (number == null) {
      number = fields.size();
      fieldNumbers.put(field, number);
      fields.add(field);
      if (field.getDeclClassType().equals(SyntheticClassType.GLOBAL)
          && field.getName().equals(ValueToNodeConversionVisitor.ARRAY_ELEMENT_FIELD_NAME)) {
        solver.setArrayElementField(number);
      }
    }
    return number;
  }

  /** The number of the field, or {@link #NONE} if it has none */
  int fieldIfPresent(@NonNull FieldSignature field) {
    return fieldNumbers.getOrDefault(field, NONE);
  }

  /** The field with the number */
  @NonNull FieldSignature fieldSignature(int number) {
    return fields.get(number);
  }

  // ---- arrays ----

  private static int[] filled(int length) {
    int[] array = new int[length];
    Arrays.fill(array, NONE);
    return array;
  }

  /** The array, or a longer copy that has the index, with {@link #NONE} in the new elements */
  private static int[] ensure(int[] array, int index) {
    if (index < array.length) {
      return array;
    }
    int length = array.length;
    int[] longer = Arrays.copyOf(array, Math.max(index + 1, length * 2));
    Arrays.fill(longer, length, longer.length, NONE);
    return longer;
  }
}
