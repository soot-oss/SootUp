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

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import sootup.callgraph.CallGraph;
import sootup.callgraph.invokedynamic.FunctionalObject;
import sootup.core.jimple.common.expr.AbstractInstanceInvokeExpr;
import sootup.core.jimple.common.stmt.InvokableStmt;
import sootup.core.signatures.MethodSignature;
import sootup.core.types.Type;
import sootup.spark.MethodBoundaryNodes.Boundary;
import sootup.spark.MethodPAGStmtVisitor.PendingVirtualCall;
import sootup.spark.Solver.CallSite;
import sootup.spark.node.AllocationNode;
import sootup.spark.node.LambdaAllocationNode;

/**
 * Resolves the virtual calls of the on-the-fly call graph. A call is only resolved for the objects
 * that are new at its receiver, and only once for all objects of a type, as they run the same
 * method.
 */
final class VirtualCalls {

  /** What decides, together with the receiver object, which method a call runs */
  private record Callee(Type receiverType, MethodSignature method) {}

  /** A virtual call; {@code callSite} differs from its statement if the call is implicit */
  private record Site(
      PendingVirtualCall call,
      InvokableStmt callSite,
      int callee,
      @Nullable MethodPAGStmtVisitor visitor) {

    /** The expression of the call, which always has a receiver */
    AbstractInstanceInvokeExpr expr() {
      return (AbstractInstanceInvokeExpr) call.expr();
    }
  }

  private static final int NO_TARGET = 0;

  // whether a target of a call is in the call graph, or the call was stopped
  private static final int STOPPED = 0;
  private static final int CALLED = 1;

  @NonNull private final IncrementalPointsToAnalysis pointsTo;
  @NonNull private final NodeFactory nodeFactory;
  @NonNull private final MethodBoundaryNodes boundaryNodes;
  @NonNull private final VirtualDispatch dispatcher;
  @NonNull private final OnTheFlyCallGraph callGraph;

  private final List<Site> sites = new ArrayList<>();
  private final Map<Callee, Integer> calleeNumbers = new HashMap<>();

  /** The targets by their number; number 0 stands for no target */
  private final List<@Nullable MethodSignature> targets = new ArrayList<>();

  private final Map<MethodSignature, Integer> targetNumbers = new HashMap<>();

  /** (callee, kind of object) to the number of the target, see {@link #kindOf(int)} */
  private final Long2IntOpenHashMap dispatch = IntPairs.newMap();

  /** (site, target) to {@link #STOPPED} or {@link #CALLED} */
  private final Long2IntOpenHashMap resolved = IntPairs.newMap();

  /**
   * Creates the resolver without any calls.
   *
   * @param pointsTo reports the objects that are new at the receivers, and gets the objects that
   *     reach {@code this} of the targets
   * @param nodeFactory gives the nodes of the receivers
   * @param boundaryNodes gives the nodes of {@code this}, the parameters and the returned values of
   *     the targets
   * @param dispatcher finds the method that a call runs on an object
   * @param callGraph receives the calls that are found
   */
  VirtualCalls(
      @NonNull IncrementalPointsToAnalysis pointsTo,
      @NonNull NodeFactory nodeFactory,
      @NonNull MethodBoundaryNodes boundaryNodes,
      @NonNull VirtualDispatch dispatcher,
      @NonNull OnTheFlyCallGraph callGraph) {
    this.pointsTo = pointsTo;
    this.nodeFactory = nodeFactory;
    this.boundaryNodes = boundaryNodes;
    this.dispatcher = dispatcher;
    this.callGraph = callGraph;
    this.targets.add(null);
  }

  /**
   * Adds a call. Its receiver is registered as a call site in the points-to analysis, which reports
   * the objects of the receiver from now on, see {@link #resolve(Set)}. Calls of the same method on
   * the same declared type get the same {@link Callee} number, so that they share the results of
   * dispatch.
   *
   * @param call the call with its expression
   * @param callSite the statement that causes the call
   * @param visitor the visitor of the method that contains the call, which adds the edges for
   *     arguments and returned values; if it is null, only the call graph is extended
   */
  void add(
      @NonNull PendingVirtualCall call,
      @NonNull InvokableStmt callSite,
      @Nullable MethodPAGStmtVisitor visitor) {
    AbstractInstanceInvokeExpr expr = (AbstractInstanceInvokeExpr) call.expr();
    int callee =
        calleeNumbers.computeIfAbsent(
            new Callee(expr.getBase().getType(), expr.getMethodSignature()),
            k -> calleeNumbers.size());
    nodeFactory
        .createNode(expr.getBase(), call.srcSig())
        .ifPresent(
            receiver -> {
              sites.add(new Site(call, callSite, callee, visitor));
              pointsTo.addCallSite(receiver, sites.size() - 1);
            });
  }

  /**
   * Resolves the calls on the objects that are new at their receivers since the last time.
   *
   * <p>For each receiver, the new objects are first grouped by their kind, see {@link
   * #kindOf(int)}. Then each call on the receiver is resolved once per kind, instead of once per
   * object.
   *
   * @param newTargets receives the statements that call new targets themselves, i.e. not implicitly
   * @return whether there are new calls
   */
  boolean resolve(@NonNull Set<CallSite> newTargets) {
    boolean[] changed = {false};
    pointsTo.reportReceivers(
        (siteNumbers, objects) -> {
          Map<Integer, ObjectSet> objectsByKind = new LinkedHashMap<>();
          for (int o = objects.next(0); o >= 0; o = objects.next(o + 1)) {
            objectsByKind.computeIfAbsent(kindOf(o), k -> new ObjectSet()).add(o);
          }
          for (int i = 0; i < siteNumbers.size(); i++) {
            int site = siteNumbers.getInt(i);
            for (Map.Entry<Integer, ObjectSet> e : objectsByKind.entrySet()) {
              changed[0] |= resolve(site, e.getKey(), e.getValue(), newTargets);
            }
          }
        });
    return changed[0];
  }

  /**
   * The kind of the object, where objects of the same kind run the same methods. For ordinary
   * objects, it is the number of their type. A lambda is a kind of its own, as lambdas of the same
   * type have different bodies. Their kinds count down from the largest int, so that they differ
   * from the numbers of types, which count up from 0.
   */
  private int kindOf(int object) {
    return pointsTo.objectNode(object) instanceof LambdaAllocationNode
        ? Integer.MAX_VALUE - object
        : pointsTo.typeNumberOf(object);
  }

  /**
   * Resolves the call on objects of one kind.
   *
   * <p>Any of the objects can stand for all in finding the target. If the call has not had this
   * target yet, it is added to the call graph, whose {@code VirtualCallResolver} can stop it. The
   * decision is stored in {@link #resolved}. If the call is in the graph, values are exchanged with
   * the target:
   *
   * <ul>
   *   <li>Arguments and returned values: once, with edges between the nodes of the caller and the
   *       target.
   *   <li>{@code this}: at each time, as only the given objects are added to it, and not all
   *       objects of the receiver. Others may run a different method.
   *   <li>For a lambda, the edges are different, as the lambda itself does not become {@code this}
   *       of its body. They are added once by {@link MethodPAGStmtVisitor#installLambdaCallEdges}.
   * </ul>
   *
   * @param number the number of the call in {@link #sites}
   * @param kind the kind of all given objects
   * @return whether there is a new call in the call graph
   */
  private boolean resolve(int number, int kind, ObjectSet objects, Set<CallSite> newTargets) {
    Site site = sites.get(number);
    AllocationNode object = pointsTo.objectNode(objects.next(0));
    int target = target(site, kind, object);
    if (target == NO_TARGET) {
      return false;
    }
    MethodSignature method = targets.get(target);
    FunctionalObject lambda = dispatcher.answeringFunctionalObject(object, site.expr());
    int state = resolved.get(IntPairs.pair(number, target));
    boolean isNew = state == IntPairs.ABSENT;
    if (isNew) {
      state = addCall(site, method, newTargets) ? CALLED : STOPPED;
      resolved.putIfAbsent(IntPairs.pair(number, target), state);
      if (state == CALLED && site.visitor() != null && lambda != null) {
        site.visitor()
            .installLambdaCallEdges(
                site.expr(), site.call().lhs(), site.call().stmt(), lambda, method);
      }
    }
    if (state == CALLED && site.visitor() != null && lambda == null) {
      Optional<Boundary> callee = boundaryNodes.of(method);
      if (callee.isPresent()) {
        if (isNew) {
          site.visitor().installVirtualCallEdges(site.expr(), site.call().lhs(), callee.get());
        }
        if (callee.get().thisNode() != null) {
          pointsTo.addObjects(callee.get().thisNode(), objects);
        }
      }
    }
    return isNew && state == CALLED;
  }

  /**
   * The number of the method that the call runs on an object of the kind, or {@link #NO_TARGET}.
   * The hierarchy is only searched once for each pair of callee and kind.
   *
   * @param object any object of the kind
   */
  private int target(Site site, int kind, AllocationNode object) {
    long key = IntPairs.pair(site.callee(), kind);
    int target = dispatch.get(key);
    if (target == IntPairs.ABSENT) {
      target = dispatcher.target(object, site.expr()).map(this::targetNumber).orElse(NO_TARGET);
      dispatch.putIfAbsent(key, target);
    }
    return target;
  }

  /** The number of the method in {@link #targets}, to which it is added if it is new there */
  private int targetNumber(MethodSignature method) {
    return targetNumbers.computeIfAbsent(
        method,
        m -> {
          targets.add(m);
          return targets.size() - 1;
        });
  }

  /**
   * Adds the call to the call graph. An implicit call, whose causing statement differs from the
   * statement of the call, is marked as such there. Otherwise, the statement is reported as one
   * with a new target.
   *
   * @param newTargets see {@link #resolve(Set)}
   * @return whether the call is in the call graph, i.e. it was not stopped
   */
  private boolean addCall(Site site, MethodSignature target, Set<CallSite> newTargets) {
    MethodSignature source = site.call().srcSig();
    boolean implicit = site.callSite() != site.call().stmt();
    CallGraph.Call call =
        implicit
            ? new CallGraph.Call(source, target, site.callSite(), site.expr())
            : new CallGraph.Call(source, target, site.callSite());
    if (!callGraph.addCall(call)) {
      return false;
    }
    if (!implicit) {
      newTargets.add(new CallSite(source, site.callSite()));
    }
    return true;
  }
}
