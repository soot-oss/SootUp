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
import sootup.core.model.Body;
import sootup.core.model.SootMethod;
import sootup.core.signatures.MethodSignature;
import sootup.core.types.PrimitiveType;
import sootup.core.types.Type;
import sootup.core.views.View;
import sootup.spark.node.Node;

/**
 * The boundary nodes of methods: those through which calls exchange values with a method, i.e. the
 * nodes of {@code this}, of the parameters and of the returned values. They are computed once per
 * method, as a method can be the target of many calls.
 */
final class MethodBoundaryNodes {

  /**
   * The boundary nodes of one method.
   *
   * @param thisNode the node of {@code this}, or null for a static method
   * @param parameters the nodes of the parameters; null for a primitive one
   * @param returnValues the nodes of the returned values
   */
  record Boundary(
      @Nullable Node thisNode, @Nullable Node[] parameters, @NonNull List<Node> returnValues) {

    /** The node of the parameter, or null if it is primitive or does not exist */
    @Nullable Node parameter(int index) {
      return index >= 0 && index < parameters.length ? parameters[index] : null;
    }
  }

  @NonNull private final View view;
  @NonNull private final NodeFactory nodeFactory;

  /** Gives the body of a method as it is analyzed, e.g. with reflective calls made explicit */
  @NonNull private final Function<SootMethod, Body> bodies;

  /** The boundaries that were computed so far; empty for a method without a body */
  private final Map<MethodSignature, Optional<Boundary>> boundaries = new HashMap<>();

  /**
   * Creates the cache, which is filled on demand.
   *
   * @param view where the methods are looked up
   * @param nodeFactory creates the nodes
   * @param bodies gives the body of a method as it is analyzed, e.g. with reflective calls made
   *     explicit
   */
  MethodBoundaryNodes(
      @NonNull View view,
      @NonNull NodeFactory nodeFactory,
      @NonNull Function<SootMethod, Body> bodies) {
    this.view = view;
    this.nodeFactory = nodeFactory;
    this.bodies = bodies;
  }

  /**
   * The boundary nodes of the method, or empty if it has no body, e.g. as it is native or not in
   * the view. It is computed at the first call for the method. The cache also stores that a method
   * has none, so that this is not looked up again.
   */
  @NonNull Optional<Boundary> of(@NonNull MethodSignature signature) {
    Optional<Boundary> known = boundaries.get(signature);
    if (known == null) {
      known =
          view.getMethod(signature)
              .filter(SootMethod::hasBody)
              .map(method -> create(signature, bodies.apply(method)));
      boundaries.put(signature, known);
    }
    return known;
  }

  /**
   * Computes the nodes from the locals that {@link Body} gives for {@code this}, the parameters and
   * the returned values. Primitive parameters and returned values are left out, as they hold no
   * objects.
   */
  private Boundary create(MethodSignature signature, Body body) {
    Local thisLocal = body.getThisLocal();
    Node thisNode = thisLocal == null ? null : node(thisLocal, signature);
    List<Type> parameterTypes = signature.getParameterTypes();
    Node[] parameters = new Node[parameterTypes.size()];
    int index = 0;
    for (Local parameter : body.getParameterLocals()) {
      if (!(parameterTypes.get(index) instanceof PrimitiveType)) {
        parameters[index] = node(parameter, signature);
      }
      index++;
    }
    List<Node> returnValues = new ArrayList<>();
    body.getReturnValues()
        .filter(value -> !(value.getType() instanceof PrimitiveType))
        .forEach(value -> nodeFactory.createNode(value, signature).ifPresent(returnValues::add));
    return new Boundary(thisNode, parameters, returnValues);
  }

  private @Nullable Node node(Local local, MethodSignature signature) {
    return nodeFactory.createNode(local, signature).orElse(null);
  }
}
