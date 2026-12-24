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
import sootup.core.jimple.common.expr.AbstractInvokeExpr;
import sootup.core.signatures.MethodSignature;
import sootup.core.types.ArrayType;
import sootup.core.types.PrimitiveType;
import sootup.core.types.ReferenceType;
import sootup.core.types.Type;
import sootup.spark.Accessors.Accessed;

/**
 * {@code Unsafe}: accesses of fields and array elements by offset, treated like {@code x.f = y} and
 * {@code y = x.f}, and {@code allocateInstance}. The field is found as described in {@link
 * Accessors}; otherwise, the access is ignored unless {@code x} is an array.
 */
final class UnsafeModel implements NativeMethodModel {

  private static final Set<String> UNSAFE = Set.of("jdk.internal.misc.Unsafe", "sun.misc.Unsafe");

  @Override
  public boolean appliesTo(@NonNull MethodSignature callee) {
    return UNSAFE.contains(callee.getDeclClassType().getFullyQualifiedName());
  }

  @Override
  public void addFlows(@NonNull NativeCall call) {
    AbstractInvokeExpr invoke = call.invokeExpr();
    if (invoke.getMethodSignature().getName().equals("allocateInstance")) {
      allocateInstance(call);
      return;
    }
    // e.g. getReference(Object o, long offset), putReference(Object o, long offset, Object x)
    List<Type> parameters = invoke.getMethodSignature().getParameterTypes();
    boolean addressesObjectByOffset =
        parameters.size() >= 2
            && parameters.get(0) instanceof ReferenceType
            && parameters.get(1) instanceof PrimitiveType.LongType;
    if (!addressesObjectByOffset) {
      return;
    }
    boolean readsReference = invoke.getType() instanceof ReferenceType;
    boolean writesReference =
        parameters.size() > 2 && parameters.get(parameters.size() - 1) instanceof ReferenceType;
    if (!readsReference && !writesReference) {
      return; // a primitive value
    }
    Value object = invoke.getArg(0);
    Optional<Accessed> accessed =
        object.getType() instanceof ArrayType
            ? Optional.of(Accessed.ARRAY_ELEMENTS)
            : call.accessed(invoke.getArg(1));
    Value written = writesReference ? invoke.getArg(invoke.getArgCount() - 1) : null;
    Value read = readsReference ? call.lhs().orElse(null) : null;
    accessed.ifPresent(a -> call.access(a, object, written, read));
  }

  /** {@code allocateInstance(Foo.class)}: a new {@code Foo}, whose constructor is not run */
  private static void allocateInstance(NativeCall call) {
    if (call.invokeExpr().getArgCount() != 1) {
      return;
    }
    Accessors accessors = call.accessors();
    Value type =
        accessors.definition(call.body(), call.stmt(), call.invokeExpr().getArg(0)).value();
    accessors.classConstant(type).ifPresent(call::allocate);
  }
}
