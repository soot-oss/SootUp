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
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.NonNull;
import sootup.core.model.SootClass;
import sootup.core.typehierarchy.TypeHierarchy;
import sootup.core.types.ArrayType;
import sootup.core.types.ClassType;
import sootup.core.types.ReferenceType;
import sootup.core.types.Type;
import sootup.core.views.View;
import sootup.spark.node.SyntheticClassType;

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

  /** Per class: whether all of its superclasses and superinterfaces are in the view */
  private final Map<ClassType, Boolean> completeSupertypes = new HashMap<>();

  TypeFilter(@NonNull View view, boolean enabled) {
    this.enabled = enabled;
    this.view = view;
    this.hierarchy = view.getTypeHierarchy();
    this.objectType = view.getIdentifierFactory().getClassType("java.lang.Object");
  }

  /** A filter that keeps all objects, as with {@code SparkOptions#isIgnoreTypes()} */
  private TypeFilter() {
    this.enabled = false;
    this.view = null;
    this.hierarchy = null;
    this.objectType = null;
  }

  /** The filter that keeps all objects, as with {@code SparkOptions#isIgnoreTypes()} */
  static final TypeFilter NONE = new TypeFilter();

  /** Whether a node of the declared type can hold every object */
  boolean holdsAll(@NonNull Type declared) {
    return !enabled
        || !(declared instanceof ReferenceType)
        || declared.equals(objectType)
        || declared instanceof SyntheticClassType;
  }

  /** Whether a node of the declared type can hold an object of the given type */
  boolean canHold(@NonNull Type declared, @NonNull Type heldType) {
    if (holdsAll(declared) || declared.equals(heldType)) {
      return true;
    }
    return computeCanHold(declared, heldType);
  }

  private boolean computeCanHold(Type declared, Type object) {
    if (!(object instanceof ClassType || object instanceof ArrayType)
        || object instanceof SyntheticClassType) {
      return true;
    }
    return hierarchy.isSubtype(declared, object)
        || !known(declared)
        || (mayHaveUnknownSupertypes(object)
            && (!known(object) || mayBeUnknownSubtype(declared, object)));
  }

  /** Whether the type or a supertype of it or of its elements is not in the view */
  private boolean mayHaveUnknownSupertypes(Type type) {
    if (type instanceof ArrayType arrayType) {
      return mayHaveUnknownSupertypes(arrayType.getBaseType());
    }
    return type instanceof ClassType classType && !hasCompleteSupertypes(classType);
  }

  /**
   * Whether the object type can be a subtype of the declared type through a supertype that is not
   * in the view: e.g. an unknown superclass can implement every interface, but an unknown
   * superinterface cannot extend a class.
   */
  private boolean mayBeUnknownSubtype(Type declared, Type object) {
    if (declared instanceof ArrayType declaredArray && object instanceof ArrayType objectArray) {
      // arrays are covariant
      return declaredArray.getDimension() == objectArray.getDimension()
          && mayBeUnknownSubtype(declaredArray.getBaseType(), objectArray.getBaseType());
    }
    if (!(declared instanceof ClassType declaredClass && object instanceof ClassType objectClass)) {
      return false;
    }
    Optional<? extends SootClass> declaredSootClass = view.getClass(declaredClass);
    if (declaredSootClass.isEmpty() || declaredSootClass.get().isInterface()) {
      return !hasCompleteSupertypes(objectClass);
    }
    return !declaredSootClass.get().isFinal() && !hasCompleteSuperclasses(objectClass);
  }

  /** Whether all superclasses of the class but java.lang.Object are in the view */
  private boolean hasCompleteSuperclasses(ClassType type) {
    Optional<ClassType> current = Optional.of(type);
    while (current.isPresent() && !current.get().equals(objectType)) {
      Optional<? extends SootClass> sootClass = view.getClass(current.get());
      if (sootClass.isEmpty()) {
        return false;
      }
      current = sootClass.get().getSuperclass().map(ClassType.class::cast);
    }
    return true;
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
