package sootup.spark;

/*-
 * #%L
 * SootUp
 * %%
 * Copyright (C) 2026 Hazem Gamal and others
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

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.NonNull;
import sootup.core.model.SootClass;
import sootup.core.signatures.FieldSignature;
import sootup.core.typehierarchy.TypeHierarchy;
import sootup.core.types.ArrayType;
import sootup.core.types.ClassType;
import sootup.core.types.ReferenceType;
import sootup.core.types.Type;
import sootup.core.views.View;
import sootup.spark.node.AllocationNode;
import sootup.spark.node.SyntheticClassType;
import sootup.spark.node.ValueToNodeConversionVisitor;

/**
 * Filters points-to sets by declared type, like Soot's type masks: a node of declared type {@code
 * T}, such as a local, a cast or a static field, can only hold objects whose type is a subtype of
 * {@code T}. Objects that cannot be there in an execution are kept out of the sets, which makes
 * them smaller and more precise. Unless the hierarchy shows that an object cannot be held, it is
 * kept: e.g. when a type or a supertype of it is not in the view, or the declared type is not a
 * reference type, as for untyped locals.
 */
final class TypeFilter {

  private final boolean enabled;
  private final View view;
  private final TypeHierarchy hierarchy;
  private final ClassType objectType;

  /** Per declared type and object type: whether the object can be held */
  private final Map<Type, Map<Type, Boolean>> canHold = new HashMap<>();

  /** Per class: whether all of its superclasses and superinterfaces are in the view */
  private final Map<ClassType, Boolean> completeSupertypes = new HashMap<>();

  TypeFilter(@NonNull View view, boolean enabled) {
    this.enabled = enabled;
    this.view = view;
    this.hierarchy = view.getTypeHierarchy();
    this.objectType = view.getIdentifierFactory().getClassType("java.lang.Object");
  }

  /** A filter that keeps all objects */
  private TypeFilter() {
    this.enabled = false;
    this.view = null;
    this.hierarchy = null;
    this.objectType = null;
  }

  /** The filter that keeps all objects, as with {@code SparkOptions#isIgnoreTypes()} */
  static final TypeFilter NONE = new TypeFilter();

  /** Whether the filter checks types, i.e. SPARK does not ignore them */
  boolean isEnabled() {
    return enabled;
  }

  /**
   * The objects of {@code incoming} that can be stored into the field of the object: for the
   * elements of an array, those of its element type; for other fields, all of them. Arrays are
   * covariant: a local typed Object[] may point to a String[], and storing an Integer through it
   * compiles. Only at runtime does the JVM reject the store, with an ArrayStoreException; without
   * this filter, SPARK would add the Integer to the String[]. Stores into fields are not filtered,
   * as in Soot: Java only allows storing a value whose static type is a subtype of the field's, and
   * the local it comes from already holds only objects of that type.
   */
  @NonNull Set<AllocationNode> filterArrayElements(
      @NonNull AllocationNode object,
      @NonNull FieldSignature field,
      @NonNull Set<AllocationNode> incoming) {
    if (object.getType() instanceof ArrayType arrayType && isArrayElementField(field)) {
      return filter(arrayType.getElementType(), incoming);
    }
    return incoming;
  }

  private static boolean isArrayElementField(FieldSignature field) {
    return field.getDeclClassType().equals(SyntheticClassType.GLOBAL)
        && field.getName().equals(ValueToNodeConversionVisitor.ARRAY_ELEMENT_FIELD_NAME);
  }

  /** The objects of {@code incoming} that a node of the declared type can hold */
  @NonNull Set<AllocationNode> filter(
      @NonNull Type declared, @NonNull Set<AllocationNode> incoming) {
    if (!enabled || incoming.isEmpty() || acceptsAll(declared)) {
      return incoming;
    }
    Set<AllocationNode> canBeHeld = null;
    for (AllocationNode o : incoming) {
      boolean accepted = canHold(declared, o.getType());
      if (!accepted && canBeHeld == null) {
        // the first rejected object: all objects before it were accepted
        canBeHeld = objectsBefore(o, incoming);
      } else if (accepted && canBeHeld != null) {
        canBeHeld.add(o);
      }
    }
    return canBeHeld == null ? incoming : canBeHeld;
  }

  /**
   * A copy of the objects that iterating {@code objects} yields before {@code object}, which it
   * contains
   */
  private static Set<AllocationNode> objectsBefore(
      AllocationNode object, Set<AllocationNode> objects) {
    Set<AllocationNode> before = new LinkedHashSet<>();
    for (AllocationNode o : objects) {
      if (o == object) {
        break;
      }
      before.add(o);
    }
    return before;
  }

  /** Whether a node of the declared type can hold an object of the given type */
  boolean canHold(@NonNull Type declared, @NonNull Type heldType) {
    if (!enabled || acceptsAll(declared) || declared.equals(heldType)) {
      return true;
    }
    return canHold
        .computeIfAbsent(declared, k -> new HashMap<>())
        .computeIfAbsent(heldType, type -> computeCanHold(declared, type));
  }

  private boolean acceptsAll(Type declared) {
    return !(declared instanceof ReferenceType)
        || declared.equals(objectType)
        || declared instanceof SyntheticClassType;
  }

  private boolean computeCanHold(Type declared, Type object) {
    if (!(object instanceof ClassType || object instanceof ArrayType)
        || object instanceof SyntheticClassType
        || !known(declared)
        || !known(object)) {
      return true;
    }
    return hierarchy.isSubtype(declared, object)
        || (object instanceof ClassType objectClass && !hasCompleteSupertypes(objectClass));
  }

  /** Whether the classes that the type consists of are in the view */
  private boolean known(Type type) {
    if (type instanceof ArrayType arrayType) {
      return known(arrayType.getBaseType());
    }
    return !(type instanceof ClassType classType) || hierarchy.contains(classType);
  }

  /** Whether all supertypes of the class but java.lang.Object are in the view */
  private boolean hasCompleteSupertypes(ClassType type) {
    Boolean cached = completeSupertypes.get(type);
    if (cached != null) {
      return cached;
    }
    boolean complete = true;
    Set<ClassType> visited = new HashSet<>();
    Deque<ClassType> worklist = new ArrayDeque<>();
    worklist.add(type);
    while (complete && !worklist.isEmpty()) {
      ClassType current = worklist.poll();
      if (!visited.add(current) || current.equals(objectType)) {
        continue;
      }
      Optional<? extends SootClass> sootClass = view.getClass(current);
      if (sootClass.isEmpty()) {
        complete = false;
      } else {
        sootClass.get().getSuperclass().ifPresent(worklist::add);
        worklist.addAll(sootClass.get().getInterfaces());
      }
    }
    completeSupertypes.put(type, complete);
    return complete;
  }
}
