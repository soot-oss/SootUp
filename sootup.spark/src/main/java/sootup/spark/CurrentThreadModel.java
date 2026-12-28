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

import java.util.Set;
import org.jspecify.annotations.NonNull;
import sootup.core.jimple.common.expr.AbstractInstanceInvokeExpr;
import sootup.core.signatures.MethodSignature;

/**
 * {@code Thread.currentThread()}: any thread that was started ({@code start0}, or {@code
 * setCurrentThread} for virtual threads), or the main thread.
 */
final class CurrentThreadModel implements NativeMethodModel {

  private static final Set<String> METHODS =
      Set.of("currentThread", "currentCarrierThread", "start0", "setCurrentThread");

  @Override
  public boolean appliesTo(@NonNull MethodSignature callee) {
    return METHODS.contains(callee.getName())
        && callee.getDeclClassType().getFullyQualifiedName().equals("java.lang.Thread");
  }

  @Override
  public void addFlows(@NonNull NativeCall call) {
    switch (call.invokeExpr().getMethodSignature().getName()) {
      case "start0" -> {
        if (call.invokeExpr() instanceof AbstractInstanceInvokeExpr invoke) {
          call.addThread(invoke.getBase());
        }
      }
      case "setCurrentThread" -> call.addThread(call.invokeExpr().getArg(0));
      default -> call.assignCurrentThread();
    }
  }
}
