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

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import sootup.core.IdentifierFactory;
import sootup.core.jimple.common.Local;
import sootup.core.jimple.common.Value;
import sootup.core.jimple.common.constant.ClassConstant;
import sootup.core.jimple.common.constant.StringConstant;
import sootup.core.jimple.common.expr.AbstractInstanceInvokeExpr;
import sootup.core.jimple.common.expr.AbstractInvokeExpr;
import sootup.core.jimple.common.expr.JCastExpr;
import sootup.core.jimple.common.ref.JFieldRef;
import sootup.core.jimple.common.stmt.JAssignStmt;
import sootup.core.jimple.common.stmt.Stmt;
import sootup.core.model.Body;
import sootup.core.model.MemberResolution;
import sootup.core.model.SootClass;
import sootup.core.model.SootField;
import sootup.core.model.SootMethod;
import sootup.core.signatures.FieldSignature;
import sootup.core.types.ClassType;
import sootup.core.views.View;

/**
 * Finds the field that an offset ({@code Unsafe}), a {@code VarHandle} or an {@code
 * AtomicReferenceFieldUpdater} gives access to. It is found if the accessor is created in the
 * method itself, or stored in a field that the static initializer of its class assigns, as is
 * usual.
 */
final class Accessors {

  /**
   * What an offset, handle or updater gives access to.
   *
   * @param field the field, or null for the elements of an array
   */
  record Accessed(@Nullable FieldSignature field, boolean isStatic) {
    static final Accessed ARRAY_ELEMENTS = new Accessed(null, false);
  }

  /** Limits the search for the definition of a value. */
  private static final int MAX_DEFINITIONS = 10;

  private final View view;
  private final IdentifierFactory identifierFactory;

  /** By the field that holds the offset, handle or updater. */
  private final Map<FieldSignature, Optional<Accessed>> byHolder = new ConcurrentHashMap<>();

  Accessors(@NonNull View view) {
    this.view = view;
    this.identifierFactory = view.getIdentifierFactory();
  }

  /** What {@code accessor}, used by {@code stmt} of {@code body}, gives access to. */
  @NonNull Optional<Accessed> accessed(
      @NonNull Body body, @NonNull Stmt stmt, @NonNull Value accessor) {
    Definition definition = definition(body, stmt, accessor);
    if (definition.value() instanceof JFieldRef fieldRef) {
      return storedIn(fieldRef.getFieldSignature());
    }
    if (!(definition.value() instanceof AbstractInvokeExpr creation)) {
      return Optional.empty();
    }
    Stmt at = definition.stmt();
    List<? extends Value> args = creation.getArgs();
    return switch (creation.getMethodSignature().getName()) {
      case "arrayElementVarHandle" -> Optional.of(Accessed.ARRAY_ELEMENTS);
      case "findVarHandle", "findStaticVarHandle" -> // (class, name, type)
          args.size() == 3 ? field(body, at, args.get(0), args.get(1)) : Optional.empty();
      case "newUpdater" -> // (class, type, name)
          args.size() == 3 ? field(body, at, args.get(0), args.get(2)) : Optional.empty();
      case "objectFieldOffset", "staticFieldOffset" -> offsetOf(body, at, args);
      default -> Optional.empty();
    };
  }

  /** {@code objectFieldOffset(Field)}, or {@code objectFieldOffset(Class, String)} */
  private Optional<Accessed> offsetOf(Body body, Stmt at, List<? extends Value> args) {
    if (args.size() == 2) {
      return field(body, at, args.get(0), args.get(1));
    }
    if (args.size() != 1) {
      return Optional.empty();
    }
    Definition reflectedField = definition(body, at, args.get(0));
    boolean fromGetDeclaredField =
        reflectedField.value() instanceof AbstractInstanceInvokeExpr getField
            && getField.getMethodSignature().getName().equals("getDeclaredField");
    if (!fromGetDeclaredField) {
      return Optional.empty();
    }
    AbstractInstanceInvokeExpr getField = (AbstractInstanceInvokeExpr) reflectedField.value();
    return field(body, reflectedField.stmt(), getField.getBase(), getField.getArg(0));
  }

  /** What the value that the static initializer assigns to {@code holder} gives access to. */
  private Optional<Accessed> storedIn(FieldSignature field) {
    FieldSignature holder =
        MemberResolution.resolveField(view, field)
            .<FieldSignature>map(SootField::getSignature)
            .orElse(field);
    Optional<Accessed> known = byHolder.get(holder);
    if (known == null) {
      byHolder.put(holder, Optional.empty()); // in case a field depends on itself
      known = assignedInStaticInitializer(holder);
      byHolder.put(holder, known);
    }
    return known;
  }

  /** Its own body suffices: the accessor is created by plain calls, not by reflection. */
  private Optional<Accessed> assignedInStaticInitializer(FieldSignature holder) {
    return view.getClass(holder.getDeclClassType())
        .flatMap(c -> c.getMethod(identifierFactory.parseMethodSubSignature("void <clinit>()")))
        .filter(SootMethod::hasBody)
        .map(SootMethod::getBody)
        .flatMap(
            body ->
                body.getStmts().stream()
                    .filter(s -> assigns(s, holder))
                    .map(s -> accessed(body, s, ((JAssignStmt) s).getRightOp()))
                    .flatMap(Optional::stream)
                    .findFirst());
  }

  private static boolean assigns(Stmt stmt, FieldSignature field) {
    return stmt instanceof JAssignStmt assign
        && assign.getLeftOp() instanceof JFieldRef ref
        && ref.getFieldSignature().equals(field);
  }

  /** The field named {@code name} of the class {@code declaringClass}, both constants. */
  private Optional<Accessed> field(Body body, Stmt at, Value declaringClass, Value name) {
    Optional<ClassType> classType = classConstant(definition(body, at, declaringClass).value());
    if (classType.isEmpty()
        || !(definition(body, at, name).value() instanceof StringConstant fieldName)) {
      return Optional.empty();
    }
    return view.getClass(classType.get()).map(SootClass::getFields).stream()
        .flatMap(Set::stream)
        .filter(f -> f.getName().equals(fieldName.getValue()))
        .map(f -> new Accessed(f.getSignature(), f.isStatic()))
        .findFirst();
  }

  /** The class of a constant such as {@code Foo.class}; empty for arrays and primitive types. */
  @NonNull Optional<ClassType> classConstant(@Nullable Value value) {
    if (!(value instanceof ClassConstant constant) || !constant.isRefType()) {
      return Optional.empty();
    }
    String descriptor = constant.getValue(); // e.g. Ljava/lang/String;
    return Optional.of(
        identifierFactory.getClassType(
            descriptor.substring(1, descriptor.length() - 1).replace('/', '.')));
  }

  /** The value that {@code value}, used by {@code stmt}, is computed from, and where. */
  record Definition(Value value, Stmt stmt) {}

  /**
   * Follows casts, and locals with a single reaching definition (see {@link
   * Local#getDefsForLocalUse}).
   */
  @NonNull Definition definition(@NonNull Body body, @NonNull Stmt stmt, @NonNull Value value) {
    for (int i = 0; i < MAX_DEFINITIONS; i++) {
      if (value instanceof JCastExpr cast) {
        value = cast.getOp();
      }
      if (!(value instanceof Local local) || !usesLocal(stmt, local)) {
        return new Definition(value, stmt);
      }
      List<Stmt> reaching = local.getDefsForLocalUse(body.getControlFlowGraph(), stmt);
      if (reaching.size() != 1 || !(reaching.get(0) instanceof JAssignStmt assign)) {
        return new Definition(value, stmt);
      }
      stmt = assign;
      value = assign.getRightOp();
    }
    return new Definition(value, stmt);
  }

  /** {@link Local#getDefsForLocalUse} requires that the stmt uses this very local. */
  private static boolean usesLocal(Stmt stmt, Local local) {
    return stmt.getUses().stream().anyMatch(v -> v == local);
  }
}
