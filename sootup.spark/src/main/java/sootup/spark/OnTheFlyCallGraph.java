package sootup.spark;

/*-
 * #%L
 * SootUp
 * %%
 * Copyright (C) 2026 Hazem Gamal and others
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

import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.NonNull;
import sootup.callgraph.CallGraph.Call;
import sootup.callgraph.MutableCallGraph;
import sootup.callgraph.scope.CallFilter;
import sootup.callgraph.scope.CallResolver;
import sootup.callgraph.scope.ExplorationVerdict;
import sootup.callgraph.scope.VirtualCallResolver;
import sootup.core.jimple.common.stmt.InvokableStmt;
import sootup.core.model.SootMethod;
import sootup.core.signatures.MethodSignature;
import sootup.core.views.View;

/**
 * The call graph that on-the-fly SPARK grows, explored as in the call graph algorithms: the {@link
 * CallResolver} decides which statements of a method get calls, and the {@link VirtualCallResolver}
 * decides for each call whether it is added and whether its target is processed. A target that only
 * calls stopping after the call reach is in the call graph, but its body is not processed until a
 * call explores it.
 */
final class OnTheFlyCallGraph {

  @NonNull private final View view;
  @NonNull private final MutableCallGraph callGraph;
  @NonNull private final Deque<MethodSignature> worklist;
  @NonNull private final CallResolver callResolver;
  @NonNull private final VirtualCallResolver virtualCallResolver;

  /** The {@link CallFilter} of each method, as the {@link CallResolver} decided once */
  private final Map<MethodSignature, CallFilter> callFilters = new HashMap<>();

  /** The targets in the call graph whose bodies no call has explored yet */
  private final Set<MethodSignature> notYetExpanded = new HashSet<>();

  OnTheFlyCallGraph(
      @NonNull View view,
      @NonNull MutableCallGraph callGraph,
      @NonNull Deque<MethodSignature> worklist,
      @NonNull CallResolver callResolver,
      @NonNull VirtualCallResolver virtualCallResolver) {
    this.view = view;
    this.callGraph = callGraph;
    this.worklist = worklist;
    this.callResolver = callResolver;
    this.virtualCallResolver = virtualCallResolver;
  }

  /** The {@link CallFilter} of the method: the calls of the method that are resolved */
  @NonNull CallFilter callFilterOf(@NonNull SootMethod method) {
    return callFilters.computeIfAbsent(
        method.getSignature(), signature -> callResolver.tryAdvanceMethod(method));
  }

  /** Whether the statement of the method gets calls */
  boolean resolves(@NonNull MethodSignature method, @NonNull InvokableStmt stmt) {
    CallFilter callFilter = callFilters.get(method);
    return callFilter == null || callFilter.resolves(stmt);
  }

  /**
   * Adds the call as the {@link VirtualCallResolver} decides for it.
   *
   * @param call the call; for an implicit call, its statement is the one that causes it
   * @return whether the call is in the call graph, i.e. it was not stopped
   */
  boolean addCall(@NonNull Call call) {
    Optional<? extends SootMethod> source = view.getMethod(call.sourceMethodSignature());
    ExplorationVerdict verdict =
        source.isPresent()
            ? virtualCallResolver.tryAdvanceCall(
                source.get(), call.targetMethodSignature(), call.invokableStmt())
            : ExplorationVerdict.EXPLORE_METHOD;
    if (verdict == ExplorationVerdict.STOP) {
      return false;
    }
    add(call, verdict == ExplorationVerdict.EXPLORE_METHOD);
    return true;
  }

  /**
   * Adds a call that the {@link VirtualCallResolver} already admitted, e.g. one of {@code
   * sootup.callgraph.StaticInitializerCalls}, and explores its target.
   */
  void addAdmittedCall(@NonNull Call call) {
    add(call, true);
  }

  private void add(Call call, boolean explore) {
    MethodSignature target = call.targetMethodSignature();
    if (!callGraph.containsMethod(target)) {
      callGraph.addMethod(target);
      if (explore) {
        worklist.add(target);
      } else {
        notYetExpanded.add(target);
      }
    } else if (explore && notYetExpanded.remove(target)) {
      // an earlier call left the target unexplored, this one explores it
      worklist.add(target);
    }
    callGraph.addCallIfAbsent(call);
  }
}
