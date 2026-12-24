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

import java.util.Optional;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import sootup.callgraph.MethodLookup;
import sootup.callgraph.invokedynamic.FunctionalObject;
import sootup.core.jimple.common.expr.AbstractInstanceInvokeExpr;
import sootup.core.model.SootMethod;
import sootup.core.signatures.MethodSignature;
import sootup.core.types.ArrayType;
import sootup.core.types.ClassType;
import sootup.core.types.Type;
import sootup.core.views.View;
import sootup.spark.node.AllocationNode;
import sootup.spark.node.LambdaAllocationNode;

/** Finds the method that a virtual or interface call runs on an object. */
final class VirtualDispatch {

  @NonNull private final View view;
  @NonNull private final MethodLookup methodLookup;

  /**
   * Creates the dispatcher.
   *
   * @param view where the classes and their methods are looked up
   * @param methodLookup resolves calls in the class hierarchy and caches the results
   */
  VirtualDispatch(@NonNull View view, @NonNull MethodLookup methodLookup) {
    this.view = view;
    this.methodLookup = methodLookup;
  }

  /** The functional object of {@code o} if it answers the call {@code expr}, else null. */
  @Nullable FunctionalObject answeringFunctionalObject(
      @NonNull AllocationNode o, @NonNull AbstractInstanceInvokeExpr expr) {
    return o instanceof LambdaAllocationNode lambda
            && lambda
                .getFunctionalObject()
                .answers(expr.getMethodSignature(), view.getTypeHierarchy())
        ? lambda.getFunctionalObject()
        : null;
  }

  /** The method that the virtual or interface call {@code expr} runs on the object {@code o}. */
  @NonNull Optional<MethodSignature> target(
      @NonNull AllocationNode o, @NonNull AbstractInstanceInvokeExpr expr) {
    FunctionalObject fo = answeringFunctionalObject(o, expr);
    return fo != null
        ? Optional.of(fo.dispatchedImplementation(view))
        : dispatch(o.getType(), expr.getBase().getType(), expr.getMethodSignature());
  }

  /**
   * Resolves a virtual / interface call given the runtime type of the receiver and the static type
   * of the receiver local, which the receiver must fit.
   */
  @NonNull Optional<MethodSignature> dispatch(
      @NonNull Type allocType, @NonNull Type declaredType, @NonNull MethodSignature calledSig) {
    if (allocType instanceof ArrayType) {
      // an array runs the methods of java.lang.Object
      allocType = view.getIdentifierFactory().getClassType("java.lang.Object");
    }
    if (!(allocType instanceof ClassType ct)) return Optional.empty();
    // resolves calledSig, then selects the method the receiver class runs; cached
    return methodLookup.dispatch(ct, declaredType, calledSig).map(SootMethod::getSignature);
  }
}
