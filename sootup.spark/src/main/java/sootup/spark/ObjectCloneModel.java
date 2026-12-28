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

import org.jspecify.annotations.NonNull;
import sootup.core.jimple.common.expr.AbstractInstanceInvokeExpr;
import sootup.core.model.MemberResolution;
import sootup.core.signatures.MethodSignature;
import sootup.core.types.ArrayType;

/**
 * {@code Object.clone}, also on arrays: as in Soot, the copy is the same abstract object. A class
 * that overrides {@code clone} has a body to analyze.
 */
final class ObjectCloneModel implements NativeMethodModel {

  @Override
  public boolean appliesTo(@NonNull MethodSignature callee) {
    return callee.getName().equals("clone") && callee.getParameterTypes().isEmpty();
  }

  @Override
  public void addFlows(@NonNull NativeCall call) {
    if (call.lhs().isPresent()
        && call.invokeExpr() instanceof AbstractInstanceInvokeExpr invoke
        && runsObjectClone(call, invoke)) {
      call.assign(invoke.getBase(), call.lhs().get());
    }
  }

  private static boolean runsObjectClone(NativeCall call, AbstractInstanceInvokeExpr invoke) {
    if (invoke.getBase().getType() instanceof ArrayType) {
      return true;
    }
    return MemberResolution.resolveMethod(call.view(), invoke.getMethodSignature())
        .map(m -> m.getDeclaringClassType().getFullyQualifiedName().equals("java.lang.Object"))
        .orElse(true);
  }
}
