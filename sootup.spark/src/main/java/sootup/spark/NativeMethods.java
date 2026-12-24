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
import java.util.function.BiConsumer;
import org.jspecify.annotations.NonNull;
import sootup.core.jimple.common.Value;
import sootup.core.jimple.common.expr.AbstractInvokeExpr;
import sootup.core.jimple.common.stmt.InvokableStmt;
import sootup.core.model.Body;
import sootup.core.signatures.MethodSignature;
import sootup.core.types.ArrayType;
import sootup.core.types.ClassType;
import sootup.core.views.View;
import sootup.spark.node.AllocationNode;
import sootup.spark.node.Node;
import sootup.spark.node.VariableNode;

/** Applies the {@link NativeMethodModel}s to the calls of a Spark run; holds their shared state. */
final class NativeMethods {

  private final List<NativeMethodModel> models;
  private final View view;
  private final NodeFactory nodeFactory;
  private final Accessors accessors;
  private final ArrayType objectArray;
  private final VariableNode threads;
  private final AllocationNode mainThread;

  NativeMethods(
      @NonNull List<NativeMethodModel> models,
      @NonNull View view,
      @NonNull NodeFactory nodeFactory) {
    this.models = List.copyOf(models);
    this.view = view;
    this.nodeFactory = nodeFactory;
    this.accessors = new Accessors(view);
    this.objectArray =
        view.getIdentifierFactory()
            .getArrayType(view.getIdentifierFactory().getClassType("java.lang.Object"), 1);
    ClassType thread = view.getIdentifierFactory().getClassType("java.lang.Thread");
    this.threads = nodeFactory.globalVariable("<threads>", thread);
    this.mainThread = nodeFactory.allocation(thread, threads.getContainingMethodSig(), "<main>");
  }

  /** Adds the flows of {@code stmt} of {@code body}, if it calls a modeled method. */
  void addFlows(
      @NonNull MethodSignature caller,
      @NonNull Body body,
      @NonNull InvokableStmt stmt,
      @NonNull AbstractInvokeExpr invokeExpr,
      @NonNull Optional<Value> lhs,
      @NonNull BiConsumer<Node, Node> addEdge) {
    MethodSignature callee = invokeExpr.getMethodSignature();
    for (NativeMethodModel model : models) {
      if (model.appliesTo(callee)) {
        model.addFlows(new NativeCall(this, caller, body, stmt, invokeExpr, lhs, addEdge));
      }
    }
  }

  View view() {
    return view;
  }

  NodeFactory nodeFactory() {
    return nodeFactory;
  }

  Accessors accessors() {
    return accessors;
  }

  ArrayType objectArray() {
    return objectArray;
  }

  /** All threads that were started, and the main thread */
  VariableNode threads() {
    return threads;
  }

  AllocationNode mainThread() {
    return mainThread;
  }
}
