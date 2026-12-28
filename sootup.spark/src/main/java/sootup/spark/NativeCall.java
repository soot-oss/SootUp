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
import java.util.function.BiConsumer;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import sootup.core.jimple.Jimple;
import sootup.core.jimple.common.Local;
import sootup.core.jimple.common.Value;
import sootup.core.jimple.common.constant.IntConstant;
import sootup.core.jimple.common.expr.AbstractInvokeExpr;
import sootup.core.jimple.common.stmt.InvokableStmt;
import sootup.core.model.Body;
import sootup.core.signatures.MethodSignature;
import sootup.core.types.ArrayType;
import sootup.core.types.ReferenceType;
import sootup.core.types.Type;
import sootup.core.views.View;
import sootup.spark.node.Node;

/**
 * A call of a JDK method without a body, given to a {@link NativeMethodModel}, with operations to
 * add the flows of objects that the call causes.
 */
public final class NativeCall {

  private final NativeMethods natives;
  private final MethodSignature caller;
  private final Body body;
  private final InvokableStmt stmt;
  private final AbstractInvokeExpr invokeExpr;
  private final Optional<Value> lhs;
  private final BiConsumer<Node, Node> addEdge;

  NativeCall(
      NativeMethods natives,
      MethodSignature caller,
      Body body,
      InvokableStmt stmt,
      AbstractInvokeExpr invokeExpr,
      Optional<Value> lhs,
      BiConsumer<Node, Node> addEdge) {
    this.natives = natives;
    this.caller = caller;
    this.body = body;
    this.stmt = stmt;
    this.invokeExpr = invokeExpr;
    this.lhs = lhs;
    this.addEdge = addEdge;
  }

  /** The method that contains the call */
  @NonNull
  public MethodSignature caller() {
    return caller;
  }

  /** The body of the caller, as Spark analyzes it */
  @NonNull
  public Body body() {
    return body;
  }

  @NonNull
  public InvokableStmt stmt() {
    return stmt;
  }

  @NonNull
  public AbstractInvokeExpr invokeExpr() {
    return invokeExpr;
  }

  /** The variable the result is assigned to, if any */
  @NonNull
  public Optional<Value> lhs() {
    return lhs;
  }

  @NonNull
  public View view() {
    return natives.view();
  }

  /** {@code to = from}, if both are of reference type */
  public void assign(@NonNull Value from, @NonNull Value to) {
    if (!(from.getType() instanceof ReferenceType) || !(to.getType() instanceof ReferenceType)) {
      return;
    }
    Optional<Node> source = natives.nodeFactory().createNode(from, caller);
    Optional<Node> target = natives.nodeFactory().createNode(to, caller);
    if (source.isPresent() && target.isPresent()) {
      addEdge.accept(source.get(), target.get());
    }
  }

  /** {@code to[*] = from[*]}; either may be declared as {@code Object} */
  public void assignElements(@NonNull Value from, @NonNull Value to) {
    if (from instanceof Local source && to instanceof Local target) {
      Local element =
          Jimple.newLocal(
              "<element of " + source.getName() + " for " + target.getName() + ">",
              view().getIdentifierFactory().getClassType("java.lang.Object"));
      assign(elementsOf(source), element);
      assign(element, elementsOf(target));
    }
  }

  /** The new object of type {@code type} that this call creates, assigned to {@code lhs} */
  void allocate(@NonNull Type type) {
    lhs.flatMap(l -> natives.nodeFactory().createNode(l, caller))
        .ifPresent(
            node -> addEdge.accept(natives.nodeFactory().allocation(type, caller, stmt), node));
  }

  /** What the offset, handle or updater {@code accessor} of this call gives access to */
  Optional<Accessors.Accessed> accessed(@NonNull Value accessor) {
    return natives.accessors().accessed(body, stmt, accessor);
  }

  Accessors accessors() {
    return natives.accessors();
  }

  /** {@code object.field = written; read = object.field}, with null for none */
  void access(
      Accessors.Accessed accessed,
      @Nullable Value object,
      @Nullable Value written,
      @Nullable Value read) {
    Value place;
    if (accessed.isStatic()) {
      place = Jimple.newStaticFieldRef(accessed.field());
    } else if (!(object instanceof Local base)) {
      return; // e.g. null
    } else if (accessed.field() == null) {
      place = elementsOf(base);
    } else {
      place = Jimple.newInstanceFieldRef(base, accessed.field());
    }
    if (written != null) {
      assign(written, place);
    }
    if (read != null) {
      assign(place, read);
    }
  }

  /** Adds {@code value} to the threads that {@code Thread.currentThread()} may return */
  void addThread(@NonNull Value value) {
    natives
        .nodeFactory()
        .createNode(value, caller)
        .ifPresent(n -> addEdge.accept(n, natives.threads()));
  }

  /** {@code lhs = } one of the threads, or the main thread */
  void assignCurrentThread() {
    addEdge.accept(natives.mainThread(), natives.threads());
    lhs.flatMap(l -> natives.nodeFactory().createNode(l, caller))
        .ifPresent(node -> addEdge.accept(natives.threads(), node));
  }

  /** The elements of an array, which may be declared as {@code Object} */
  private Value elementsOf(Local local) {
    Local array = local;
    if (!(local.getType() instanceof ArrayType)) {
      array = Jimple.newLocal("<" + local.getName() + " as array>", natives.objectArray());
      assign(local, array);
    }
    return Jimple.newArrayRef(array, IntConstant.getInstance(0));
  }
}
