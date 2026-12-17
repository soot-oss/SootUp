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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import sootup.callgraph.invokedynamic.FunctionalObject;
import sootup.core.jimple.common.constant.StringConstant;
import sootup.core.signatures.FieldSignature;
import sootup.core.signatures.MethodSignature;
import sootup.core.types.Type;
import sootup.spark.PAGEdge.EdgeType;
import sootup.spark.node.AllocationNode;
import sootup.spark.node.InstanceFieldRefNode;
import sootup.spark.node.LambdaAllocationNode;
import sootup.spark.node.Node;
import sootup.spark.node.StaticFieldRefNode;
import sootup.spark.node.ValueToNodeConversionVisitor;
import sootup.spark.node.VariableNode;

/**
 * Explains why a node points to an object, for debugging.
 *
 * <p>The solver does not record where the objects in its sets come from, as this would cost time
 * and memory in every run. Instead, the way of an object is found afterwards, from the edges of the
 * PAG and the finished points-to sets: a search goes backwards from the node, but only to nodes
 * that also point to the object, until it gets to where the object is created. It is a
 * breadth-first search, so it finds a shortest way, where passing through a field counts as one
 * step. There can be others.
 *
 * <p>The PAG contains all nodes and edges as they were added, also where the solver has merged
 * cycles. So the explanation is in terms of the program.
 */
final class FlowExplainer {

  /** An edge of the PAG with the numbers of its nodes */
  private record Edge(int source, int target, EdgeType type) {}

  /**
   * How the search got to a node.
   *
   * @param steps the steps from this node to the next one: one edge, or a store and a load
   * @param next the node, closer to the one to explain, from which the search came here
   */
  private record Visit(List<FlowStep> steps, @Nullable Visit next) {}

  private final VirtualDispatch dispatcher;
  private final PAG pag;
  private final IncrementalPointsToAnalysis solution;

  /** The edges to each node, except stores */
  private final Map<Integer, List<Edge>> incoming = new HashMap<>();

  /** The stores to each field, of whatever object */
  private final Map<FieldSignature, List<Edge>> stores = new HashMap<>();

  /**
   * Prepares explanations by indexing the edges of the PAG, which must be complete.
   *
   * @param solution the solved points-to sets of the PAG
   * @param dispatcher finds the method that a virtual call runs on an object
   */
  FlowExplainer(
      @NonNull IncrementalPointsToAnalysis solution, @NonNull VirtualDispatch dispatcher) {
    this.dispatcher = dispatcher;
    this.pag = solution.getPag();
    this.solution = solution;
    pag.forEachEdge(
        (source, target, type) -> {
          Edge edge = new Edge(source, target, type);
          if (type != EdgeType.STORE) {
            incoming.computeIfAbsent(target, k -> new ArrayList<>()).add(edge);
          } else if (pag.node(target) instanceof InstanceFieldRefNode ref) {
            stores.computeIfAbsent(ref.getField(), k -> new ArrayList<>()).add(edge);
          }
        });
  }

  /**
   * The way of the object from its creation to the node.
   *
   * @param node a variable, or a static or instance field reference
   * @return the steps, or empty if the node does not point to the object
   */
  Optional<List<FlowStep>> explain(@NonNull Node node, @NonNull AllocationNode object) {
    int number = solution.objectIfPresent(object);
    if (number < 0) {
      return Optional.empty();
    }
    Deque<Integer> worklist = new ArrayDeque<>();
    Map<Integer, Visit> visits = new HashMap<>();
    Set<InstanceFieldRefNode> visitedRefs = new HashSet<>();
    if (node instanceof InstanceFieldRefNode ref) {
      // a field that is not read in the program has no node in the PAG
      visitStores(ref, null, null, number, visits, worklist);
    } else {
      int start = pag.numberIfPresent(node);
      if (start < 0 || !solution.pointsTo(node).contains(number)) {
        return Optional.empty();
      }
      visits.put(start, new Visit(List.of(), null));
      worklist.add(start);
    }
    int origin = pag.numberIfPresent(object);
    while (!worklist.isEmpty() && !visits.containsKey(origin)) {
      int target = worklist.poll();
      Visit visit = visits.get(target);
      for (Edge edge : incoming.getOrDefault(target, List.of())) {
        if (pag.node(edge.source()) instanceof InstanceFieldRefNode ref) {
          if (edge.type() == EdgeType.LOAD && visitedRefs.add(ref)) {
            visitStores(ref, pag.node(target), visit, number, visits, worklist);
          }
        } else if (!visits.containsKey(edge.source()) && passes(edge, object, number)) {
          FlowStep step =
              new FlowStep(pag.node(edge.source()), pag.node(target), edge.type(), null);
          visits.put(edge.source(), new Visit(List.of(step), visit));
          worklist.add(edge.source());
        }
      }
    }
    if (!visits.containsKey(origin)) {
      return Optional.empty();
    }
    List<FlowStep> steps = new ArrayList<>();
    for (Visit visit = visits.get(origin); visit != null; visit = visit.next()) {
      steps.addAll(visit.steps());
    }
    return Optional.of(List.copyOf(steps));
  }

  /**
   * Visits the nodes from which the object is stored into the field that the reference {@code b.f}
   * reads. Such a store {@code x.f = y} needs an object that both {@code b} and {@code x} point to,
   * and whose field points to the object.
   *
   * @param target the variable that the field is loaded into, or null if the reference itself is to
   *     be explained
   * @param next the visit of {@code target}
   * @param object the number of the object to explain
   */
  private void visitStores(
      InstanceFieldRefNode ref,
      @Nullable Node target,
      @Nullable Visit next,
      int object,
      Map<Integer, Visit> visits,
      Deque<Integer> worklist) {
    ObjectSet bases = new ObjectSet();
    ObjectSet candidates = solution.pointsTo(ref.getBase());
    for (int o = candidates.next(0); o >= 0; o = candidates.next(o + 1)) {
      if (solution.fieldPointsTo(o, ref.getField(), object)) {
        bases.add(o);
      }
    }
    if (bases.isEmpty()) {
      return;
    }
    for (Edge store : stores.getOrDefault(ref.getField(), List.of())) {
      if (visits.containsKey(store.source()) || !holds(store.source(), object)) {
        continue;
      }
      InstanceFieldRefNode written = (InstanceFieldRefNode) pag.node(store.target());
      int common = firstCommon(bases, solution.pointsTo(written.getBase()));
      if (common >= 0) {
        AllocationNode base = solution.objectNode(common);
        List<FlowStep> steps = new ArrayList<>();
        steps.add(new FlowStep(pag.node(store.source()), written, EdgeType.STORE, base));
        if (target != null) {
          steps.add(new FlowStep(ref, target, EdgeType.LOAD, base));
        }
        visits.put(store.source(), new Visit(steps, next));
        worklist.add(store.source());
      }
    }
  }

  /** The first object that is in both sets, or -1 if there is none */
  private static int firstCommon(ObjectSet a, ObjectSet b) {
    for (int o = a.next(0); o >= 0; o = a.next(o + 1)) {
      if (b.contains(o)) {
        return o;
      }
    }
    return -1;
  }

  /**
   * Whether the object gets along the allocation or assignment edge, given that its target points
   * to the object. An edge from the receiver of a virtual call to {@code this} of a target only
   * passes on the objects that run this target.
   */
  private boolean passes(Edge edge, AllocationNode object, int number) {
    if (!holds(edge.source(), number)) {
      return false;
    }
    if (!solution.isReceiverEdge(edge.source(), edge.target())) {
      return true;
    }
    Type receiverType = pag.node(edge.source()).getType();
    MethodSignature method = pag.node(edge.target()).getContainingMethodSig();
    return dispatcher
        .dispatch(object.getType(), receiverType, method)
        .filter(method::equals)
        .isPresent();
  }

  /** Whether the node is the object, or points to it */
  private boolean holds(int node, int object) {
    return pag.node(node) instanceof AllocationNode allocation
        ? solution.objectIfPresent(allocation) == object
        : solution.pointsTo(pag.node(node)).contains(object);
  }

  /** The node in readable form, with the method it belongs to, unless it is the same in all */
  static String describe(@NonNull Node node) {
    if (node instanceof StaticFieldRefNode ref) {
      return ref.getField().toString();
    }
    String in = " in " + node.getContainingMethodSig();
    if (node instanceof InstanceFieldRefNode ref) {
      return ref.getBase().getName() + "." + ref.getField().getName() + in;
    }
    if (node instanceof VariableNode variable) {
      return variable.getName() + in;
    }
    if (node instanceof AllocationNode object) {
      return describeObject(object, in);
    }
    return node.toString();
  }

  /** The object in readable form. A constant is the same object in all methods. */
  private static String describeObject(AllocationNode object, String in) {
    if (object instanceof LambdaAllocationNode lambda) {
      FunctionalObject functional = lambda.getFunctionalObject();
      return "lambda " + functional.functionalInterface() + in;
    }
    Object site = object.getAllocationSite();
    if (site == null) {
      return "any " + object.getType();
    }
    if (site instanceof StringConstant string) {
      return string.toString();
    }
    Optional<? extends Type> represented = ValueToNodeConversionVisitor.representedClass(object);
    if (represented.isPresent()) {
      return represented.get() + ".class";
    }
    // the sites of `new` expressions are numbers, which tell apart the objects of a method
    return site instanceof Number
        ? "new " + object.getType() + " #" + site + in
        : object.getType() + " " + site + in;
  }
}
