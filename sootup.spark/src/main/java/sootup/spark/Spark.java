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
import lombok.Builder;
import lombok.NonNull;
import sootup.callgraph.CallGraph;
import sootup.callgraph.implicit.ImplicitCallModel;
import sootup.callgraph.invokedynamic.DynamicInvokeResolver;
import sootup.callgraph.reflection.ReflectionModel;
import sootup.callgraph.scope.CallResolver;
import sootup.callgraph.scope.VirtualCallResolver;
import sootup.core.signatures.MethodSignature;
import sootup.core.views.View;

/**
 * Main access point to SPARK's functionality.
 *
 * <p>Exposes a {@link PointsToAnalysis} and the call graph it gives: built on-the-fly when {@code
 * SparkOptions#isOnFlyCallGraph()} is set, otherwise the call graph the PAG is built on (CHA
 * up-front, or supplied by the client) narrowed to the calls the points-to sets allow. Lower-level
 * components such as the solver are package-private; clients should not bypass this facade.
 *
 * <pre>
 *   Spark spark = Spark.builder()
 *       .view(view)
 *       .entryPoints(List.of(mainSig))
 *       .sparkOptions(SparkOptions.builder().onFlyCallGraph(true).build())
 *       .build();
 *   PointsToAnalysis pta = spark.getPointsToAnalysis();
 *   CallGraph cg = spark.getCallGraph();
 * </pre>
 *
 * <p>To reuse a call graph the client already computed instead of having SPARK run CHA, pass it via
 * {@code callGraph(...)}. This is ignored (with a warning logged) when {@code onFlyCallGraph} is
 * on, since OTF mode grows its own call graph incrementally from the entry points instead of
 * consuming one.
 *
 * <p>{@code callResolver(...)} (default {@code DefaultCallResolver}), {@code
 * virtualCallResolver(...)} (default {@code VirtualCallResolver.all()}) and {@code
 * seedEntryPointClinits(...)} (default {@code true}) decide how the call graph is explored, as in
 * the call graph algorithms: in OTF mode, which statements of a reached method get calls, whether
 * each call is added and its target analyzed, and whether the static initializers of the entry
 * points' classes are entry methods; otherwise, the same for the CHA call graph that Spark builds.
 * The PAG of every method in the call graph is built, also of one whose calls are excluded. A
 * pre-built {@code callGraph} brings its own call graph.
 *
 * <p>{@code reflectionModel(...)} (default {@code ReflectionModel.none()}) makes reflective calls
 * explicit in every body Spark reads. {@code dynamicInvokeResolver(...)} (default {@code
 * DynamicInvokeResolver.bootstrapMethodHandles()}) decides invokedynamic targets; values captured
 * by a lambda flow into its body. When passing a pre-built {@code callGraph}, build it with the
 * same model and resolver instances, else reflective/invokedynamic edges and PAG disagree.
 *
 * <p>{@code implicitCallModel(...)} (default {@link ImplicitCallModel#threadStart()}): calls that
 * methods perform implicitly, e.g. {@code Thread.start()} calling {@code run()}, for OTF mode and
 * Spark's own CHA. A pre-built {@code callGraph} brings its own implicit calls ({@code
 * CallGraph.Call#implicitInvocation()}). Either way, an implicit call is dispatched on the
 * points-to set of its invocation's receiver, whose values flow into the callee, and attributed to
 * the causing statement.
 */
public class Spark {

  private final Solver solver;
  private boolean solved;
  private PointsToAnalysis pta;
  private CallGraph pointsToCallGraph;

  @Builder
  Spark(
      @NonNull View view,
      List<MethodSignature> entryPoints,
      SparkOptions sparkOptions,
      CallGraph callGraph,
      ReflectionModel reflectionModel,
      DynamicInvokeResolver dynamicInvokeResolver,
      ImplicitCallModel implicitCallModel,
      CallResolver callResolver,
      VirtualCallResolver virtualCallResolver,
      Boolean seedEntryPointClinits) {
    this.solver =
        Solver.builder()
            .view(view)
            .entryPoints(entryPoints)
            .sparkOptions(sparkOptions)
            .callGraph(callGraph)
            .reflectionModel(reflectionModel)
            .dynamicInvokeResolver(dynamicInvokeResolver)
            .implicitCallModel(implicitCallModel)
            .callResolver(callResolver)
            .virtualCallResolver(virtualCallResolver)
            .seedEntryPointClinits(seedEntryPointClinits)
            .build();
  }

  /**
   * Builds the pointer assignment graph and (in OTF mode) the call graph. Invoked automatically by
   * the accessors; calling it explicitly is optional and idempotent.
   */
  public void solve() {
    if (!solved) {
      solver.solve();
      solved = true;
    }
  }

  /**
   * Returns the call graph that the points-to sets give. When {@code
   * SparkOptions#isOnFlyCallGraph()} is set, it is grown on-the-fly during {@link #solve()}.
   * Otherwise it is the call graph the PAG was built on (the one passed to the builder, or one
   * built via class-hierarchy analysis), without the virtual and interface calls that no object the
   * receiver points to dispatches to, and without the methods that are then no longer reachable.
   * The result is cached.
   */
  public CallGraph getCallGraph() {
    solve();
    if (solver.getSparkOptions().isOnFlyCallGraph()) {
      return solver.getCallGraph();
    }
    if (pointsToCallGraph == null) {
      pointsToCallGraph = solver.pointsToCallGraph(getPointsToAnalysis());
    }
    return pointsToCallGraph;
  }

  /** Returns a points-to analysis over the solved PAG. The result is cached. */
  public PointsToAnalysis getPointsToAnalysis() {
    solve();
    if (pta == null) {
      pta = PointsToAnalysis.fromSolver(solver);
    }
    return pta;
  }

  /** Returns the underlying pointer assignment graph — intended for inspection and debugging. */
  public PAG getPag() {
    solve();
    return solver.getPag();
  }

  public SparkOptions getSparkOptions() {
    return solver.getSparkOptions();
  }
}
