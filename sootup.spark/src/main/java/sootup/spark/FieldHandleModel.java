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
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.NonNull;
import sootup.core.jimple.common.Value;
import sootup.core.jimple.common.expr.AbstractInstanceInvokeExpr;
import sootup.core.signatures.MethodSignature;
import sootup.core.types.ArrayType;
import sootup.spark.Accessors.Accessed;

/**
 * {@code VarHandle} and {@code AtomicReferenceFieldUpdater}: e.g. {@code handle.compareAndSet(x,
 * expected, y)} is treated like {@code x.f = y}. The field is found as described in {@link
 * Accessors}; otherwise, the access is ignored unless {@code x} is an array.
 */
final class FieldHandleModel implements NativeMethodModel {

  private static final Set<String> HANDLES =
      Set.of(
          "java.lang.invoke.VarHandle", "java.util.concurrent.atomic.AtomicReferenceFieldUpdater");

  /** Prefixes of methods that return the value, e.g. getAcquire, getAndSet */
  private static final List<String> READING = List.of("get", "compareAndExchange");

  /** Prefixes of methods whose last argument is the new value, e.g. setVolatile, compareAndSet */
  private static final List<String> WRITING =
      List.of("set", "lazySet", "compareAnd", "weakCompareAnd", "getAndSet");

  @Override
  public boolean appliesTo(@NonNull MethodSignature callee) {
    return HANDLES.contains(callee.getDeclClassType().getFullyQualifiedName());
  }

  @Override
  public void addFlows(@NonNull NativeCall call) {
    if (!(call.invokeExpr() instanceof AbstractInstanceInvokeExpr invoke)) {
      return; // e.g. the factory method newUpdater
    }
    String name = invoke.getMethodSignature().getName();
    boolean reads = READING.stream().anyMatch(name::startsWith);
    boolean writes = WRITING.stream().anyMatch(name::startsWith);
    if (!reads && !writes) {
      return; // e.g. varType()
    }
    // the first argument is the object, unless the field is static: handle.set(y)
    boolean hasArguments = invoke.getArgCount() > 0;
    Value object = hasArguments ? invoke.getArg(0) : null;
    boolean onArray = object != null && object.getType() instanceof ArrayType;
    Value written = writes && hasArguments ? invoke.getArg(invoke.getArgCount() - 1) : null;
    Value read = reads ? call.lhs().orElse(null) : null;
    call.accessed(invoke.getBase())
        .or(() -> onArray ? Optional.of(Accessed.ARRAY_ELEMENTS) : Optional.empty())
        .ifPresent(a -> call.access(a, object, written, read));
  }
}
