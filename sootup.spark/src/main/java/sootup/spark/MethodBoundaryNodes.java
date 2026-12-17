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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import sootup.core.jimple.common.Local;
import sootup.core.jimple.common.ref.JParameterRef;
import sootup.core.jimple.common.ref.JThisRef;
import sootup.core.jimple.common.stmt.JIdentityStmt;
import sootup.core.jimple.common.stmt.JReturnStmt;
import sootup.core.jimple.common.stmt.Stmt;
import sootup.core.model.Body;
import sootup.core.model.SootMethod;
import sootup.core.signatures.MethodSignature;
import sootup.core.types.PrimitiveType;
import sootup.core.views.View;
import sootup.spark.node.Node;

/**
 * The nodes through which calls exchange values with a method. They are computed once per method,
 * as a method can be the target of many calls.
 */
final class MethodInterfaces {

  /**
   * The nodes of one method.
   *
   * @param thisNode the node of {@code this}, or null for a static method
   * @param parameters the nodes of the parameters; null for a primitive or unused one
   * @param returnValues the nodes of the returned values
   */
  record MethodInterface(
      @Nullable Node thisNode, @Nullable Node[] parameters, @NonNull List<Node> returnValues) {

    /** The node of the parameter, or null if it is primitive, unused or does not exist */
    @Nullable Node parameter(int index) {
      return index >= 0 && index < parameters.length ? parameters[index] : null;
    }
  }

  @NonNull private final View view;
  @NonNull private final NodeFactory nodeFactory;

  /** Gives the body of a method as it is analyzed, e.g. with reflective calls made explicit */
  @NonNull private final Function<SootMethod, Body> bodies;

  /** The interfaces that were computed so far; empty for a method without a body */
  private final Map<MethodSignature, Optional<MethodInterface>> interfaces = new HashMap<>();

  /**
   * Creates the cache, which is filled on demand.
   *
   * @param view where the methods are looked up
   * @param nodeFactory creates the nodes
   * @param bodies gives the body of a method as it is analyzed, e.g. with reflective calls made
   *     explicit
   */
  MethodInterfaces(
      @NonNull View view,
      @NonNull NodeFactory nodeFactory,
      @NonNull Function<SootMethod, Body> bodies) {
    this.view = view;
    this.nodeFactory = nodeFactory;
    this.bodies = bodies;
  }

  /**
   * The interface of the method, or empty if it has no body, e.g. as it is native or not in the
   * view. It is computed at the first call for the method. The cache also stores that a method has
   * none, so that this is not looked up again.
   */
  @NonNull Optional<MethodInterface> of(@NonNull MethodSignature signature) {
    Optional<MethodInterface> known = interfaces.get(signature);
    if (known == null) {
      known =
          view.getMethod(signature)
              .filter(SootMethod::hasBody)
              .map(method -> create(signature, bodies.apply(method)));
      interfaces.put(signature, known);
    }
    return known;
  }

  /**
   * Computes the interface from the body, in one pass over the statements.
   *
   * <ul>
   *   <li>{@code x := @this} and {@code x := @parameter0} show which locals receive {@code this}
   *       and the parameters. A parameter without such a statement is unused and keeps the node
   *       null.
   *   <li>{@code return x} shows what the method returns. There can be several of them.
   * </ul>
   *
   * <p>Primitive parameters and returned values are left out, as they hold no objects.
   */
  private MethodInterface create(MethodSignature signature, Body body) {
    Node thisNode = null;
    Node[] parameters = new Node[signature.getParameterTypes().size()];
    List<Node> returnValues = new ArrayList<>();
    for (Stmt stmt : body.getStmts()) {
      if (stmt instanceof JIdentityStmt identity) {
        Local local = identity.getLeftOp();
        if (identity.getRightOp() instanceof JThisRef) {
          thisNode = nodeFactory.createNode(local, signature).orElse(null);
        } else if (identity.getRightOp() instanceof JParameterRef parameter
            && !(parameter.getType() instanceof PrimitiveType)
            && parameter.getIndex() < parameters.length) {
          parameters[parameter.getIndex()] = nodeFactory.createNode(local, signature).orElse(null);
        }
      } else if (stmt instanceof JReturnStmt returnStmt
          && !(returnStmt.getOp().getType() instanceof PrimitiveType)) {
        nodeFactory.createNode(returnStmt.getOp(), signature).ifPresent(returnValues::add);
      }
    }
    return new MethodInterface(thisNode, parameters, returnValues);
  }
}
