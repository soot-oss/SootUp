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
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NonNull;
import lombok.experimental.FieldDefaults;
import lombok.experimental.NonFinal;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import sootup.callgraph.CallGraph;
import sootup.callgraph.ClassHierarchyAnalysisAlgorithm;
import sootup.callgraph.GraphBasedCallGraph;
import sootup.callgraph.MethodLookup;
import sootup.callgraph.MutableCallGraph;
import sootup.callgraph.StaticInitializerCalls;
import sootup.callgraph.implicit.CallTargets;
import sootup.callgraph.implicit.ImplicitCallContext;
import sootup.callgraph.implicit.ImplicitCallModel;
import sootup.callgraph.invokedynamic.DynamicInvokeResolver;
import sootup.callgraph.invokedynamic.FunctionalObject;
import sootup.callgraph.reflection.ReflectionModel;
import sootup.callgraph.scope.CallFilter;
import sootup.callgraph.scope.CallResolver;
import sootup.callgraph.scope.VirtualCallResolver;
import sootup.core.jimple.basic.EquivKey;
import sootup.core.jimple.common.expr.AbstractInstanceInvokeExpr;
import sootup.core.jimple.common.expr.JInterfaceInvokeExpr;
import sootup.core.jimple.common.expr.JVirtualInvokeExpr;
import sootup.core.jimple.common.stmt.InvokableStmt;
import sootup.core.jimple.common.stmt.JInvokeStmt;
import sootup.core.jimple.common.stmt.Stmt;
import sootup.core.model.Body;
import sootup.core.model.SootMethod;
import sootup.core.signatures.MethodSignature;
import sootup.core.signatures.MethodSubSignature;
import sootup.core.types.ArrayType;
import sootup.core.types.ClassType;
import sootup.core.types.Type;
import sootup.core.views.View;
import sootup.spark.node.AllocationNode;
import sootup.spark.node.LambdaAllocationNode;

@Getter
@FieldDefaults(makeFinal = true, level = AccessLevel.PRIVATE)
@Slf4j
class Solver {

  private View view;
  private final MethodLookup methodLookup;
  private CallGraph callGraph;
  private PAG pag;
  private List<MethodSignature> entryPoints;
  private SparkOptions sparkOptions;

  /** Keeps out of the points-to sets the objects that a node's declared type cannot hold */
  private TypeFilter typeFilter;

  private ReflectionModel reflectionModel;
  private DynamicInvokeResolver dynamicInvokeResolver;
  private ImplicitCallModel implicitCallModel;
  private CallResolver callResolver;

  /**
   * Admits the calls to static initializers: in OTF mode those that reachable statements trigger,
   * otherwise those of the CHA call graph that SPARK builds when none is given.
   */
  private VirtualCallResolver virtualCallResolver;

  /** Whether the static initializers of the entry points' classes are entry methods too */
  private boolean seedEntryPointClinits;

  /** OTF mode: the calls to static initializers that the statements of a method trigger */
  private StaticInitializerCalls staticInitializerCalls;

  private ImplicitCallContext implicitCallContext;

  /**
   * OTF mode: the context for virtual calls that still have no targets when points-to reaches a
   * fixpoint, see {@link #implicitCallsWithoutTargets}.
   */
  private ImplicitCallContext unknownTargetsContext;

  /**
   * OTF mode: the virtual calls that may have implicit invocations, with the method that contains
   * them, until points-to reaches a fixpoint.
   */
  private Set<CallSite> implicitCallSitesWithoutTargets = new LinkedHashSet<>();

  /** OTF mode: synthetic statement of an implicit invocation -> the statement causing it. */
  private Map<InvokableStmt, InvokableStmt> implicitCallSites = new IdentityHashMap<>();

  /** OTF mode: per causing statement, the implicit invocations that are queued already. */
  private Map<InvokableStmt, Set<EquivKey<AbstractInstanceInvokeExpr>>> otfImplicitInvokes =
      new IdentityHashMap<>();

  private IncrementalPointsToAnalysis incrementalAnalysis;

  private NodeFactory nodeFactory;
  private MethodBoundaryNodes boundaryNodes;

  /**
   * The bodies of the methods that calls have been bound to, or that have been searched for
   * functional objects, but that are not processed themselves yet, see {@link #takeBody}
   */
  private Map<MethodSignature, Body> unprocessedBodies = new HashMap<>();

  /**
   * The methods whose bodies {@link #takeBody} has given out. Reading such a body again would
   * create new statements, which no longer match those that the PAG and the call graph refer to.
   */
  private final Set<MethodSignature> processedMethods = new HashSet<>();

  /** Whether {@link #solve()} was invoked: the PAG is built only once */
  @NonFinal private boolean solved;

  /**
   * The defaults of the parameters are those of {@link SparkBuilder}.
   *
   * @param callGraph the call graph to build the PAG on, or null to build it: on the fly or by CHA
   */
  Solver(
      @NonNull View view,
      @NonNull List<MethodSignature> entryPoints,
      @NonNull SparkOptions sparkOptions,
      @Nullable CallGraph callGraph,
      @NonNull ReflectionModel reflectionModel,
      @NonNull DynamicInvokeResolver dynamicInvokeResolver,
      @NonNull ImplicitCallModel implicitCallModel,
      @NonNull CallResolver callResolver,
      @NonNull VirtualCallResolver virtualCallResolver,
      boolean seedEntryPointClinits) {
    this.view = view;
    this.methodLookup = new MethodLookup(view);
    this.callResolver = callResolver;
    this.virtualCallResolver = virtualCallResolver;
    this.seedEntryPointClinits = seedEntryPointClinits;
    this.staticInitializerCalls = new StaticInitializerCalls(view, this.virtualCallResolver);
    this.reflectionModel = reflectionModel;
    this.dynamicInvokeResolver = dynamicInvokeResolver;
    this.implicitCallModel = implicitCallModel;
    this.entryPoints = entryPoints;
    this.sparkOptions = sparkOptions;
    this.pag = new PAG(this.sparkOptions);
    this.typeFilter = new TypeFilter(view, !this.sparkOptions.isIgnoreTypes());
    this.incrementalAnalysis = new IncrementalPointsToAnalysis(this.pag, this.typeFilter);
    this.nodeFactory = new NodeFactory(this.sparkOptions, view);
    this.boundaryNodes = new MethodBoundaryNodes(view, this.nodeFactory, this::body);
    this.implicitCallContext =
        ImplicitCallContext.of(
            methodLookup,
            // OTF mode follows into every concrete method
            SootMethod::isConcrete,
            (caller, stmt) -> CallTargets.known(callTargetsAt(caller, stmt)));
    this.unknownTargetsContext =
        ImplicitCallContext.of(
            methodLookup, SootMethod::isConcrete, (caller, stmt) -> CallTargets.unknown());
    if (this.sparkOptions.isOnFlyCallGraph()) {
      if (callGraph != null) {
        log.warn(
            "a pre-built call graph was supplied but onFlyCallGraph is enabled; discarding it "
                + "since OTF mode grows its own call graph incrementally from the entry points");
      }
      this.callGraph = initialOnTheFlyCallGraph();
    } else {
      if (this.sparkOptions.isTypesForInvoke()) {
        log.warn(
            "typesForInvoke has no effect without onFlyCallGraph: reflective calls are resolved "
                + "while the call graph is built");
      }
      this.callGraph = callGraph != null ? callGraph : chaCallGraph();
    }
  }

  /**
   * OTF mode: the call graph to grow, without calls yet; its roots are the entry points and, with
   * {@code seedEntryPointClinits}, the static initializers of their classes, as in the call graph
   * algorithms
   */
  private MutableCallGraph initialOnTheFlyCallGraph() {
    requireEntryPoints(entryPoints);
    List<MethodSignature> roots = new ArrayList<>(entryPoints);
    if (seedEntryPointClinits) {
      roots.addAll(staticInitializerCalls.ofEntryPoints(entryPoints));
    }
    GraphBasedCallGraph cg = new GraphBasedCallGraph(roots);
    roots.forEach(cg::addMethod);
    return cg;
  }

  /** The CHA call graph of the entry points, when no call graph is given and none is built OTF */
  private CallGraph chaCallGraph() {
    requireEntryPoints(entryPoints);
    return new ClassHierarchyAnalysisAlgorithm(
            view,
            callResolver,
            virtualCallResolver,
            seedEntryPointClinits,
            reflectionModel,
            dynamicInvokeResolver,
            implicitCallModel)
        .initialize(entryPoints);
  }

  private static void requireEntryPoints(List<MethodSignature> entryPoints) {
    if (entryPoints.isEmpty()) {
      throw new IllegalArgumentException(
          "entryPoints is required unless a pre-built callGraph is supplied");
    }
  }

  /**
   * Builds the PAG, and in OTF mode the call graph, and solves the points-to sets. Only the first
   * invocation does so: building the PAG again would read the bodies again, see {@link #takeBody}.
   */
  void solve() {
    if (solved) {
      return;
    }
    solved = true;
    if (sparkOptions.isOnFlyCallGraph()) {
      solveOnTheFly();
    } else {
      List<SootMethod> methods =
          callGraph.getMethodSignatures().stream()
              .flatMap(sig -> view.getMethod(sig).stream())
              .filter(SootMethod::hasBody)
              .map(SootMethod.class::cast)
              .toList();
      Map<MethodSignature, List<FunctionalObject>> functionalObjects = new HashMap<>();
      for (SootMethod method : methods) {
        body(method).getStmts().stream()
            .flatMap(stmt -> FunctionalObject.of(stmt, dynamicInvokeResolver, view).stream())
            .forEach(
                fo ->
                    functionalObjects
                        .computeIfAbsent(fo.dispatchedImplementation(view), k -> new ArrayList<>())
                        .add(fo));
      }
      methods.forEach(method -> buildMethodPAG(method, functionalObjects));
      incrementalAnalysis.mergeCycles();
      incrementalAnalysis.propagate();
    }
  }

  /**
   * OTF mode: queues the implicit invocations of {@code stmt} that are not queued yet, as virtual
   * calls on synthetic statements. Returns whether there were new ones.
   */
  private boolean addImplicitCalls(
      MethodSignature method,
      Body body,
      InvokableStmt stmt,
      List<MethodPAGStmtVisitor.PendingVirtualCall> pending,
      ImplicitCallContext context) {
    boolean added = false;
    for (AbstractInstanceInvokeExpr invoke : implicitCallModel.resolve(context, body, stmt)) {
      // the model creates new invocations each time: compare them by Jimple equivalence
      if (otfImplicitInvokes
          .computeIfAbsent(stmt, k -> new HashSet<>())
          .add(new EquivKey<>(invoke))) {
        InvokableStmt synthetic = new JInvokeStmt(invoke, stmt.getPositionInfo());
        implicitCallSites.put(synthetic, stmt);
        pending.add(
            new MethodPAGStmtVisitor.PendingVirtualCall(
                method, invoke, Optional.empty(), synthetic));
        added = true;
      }
    }
    return added;
  }

  /**
   * OTF mode, at a fixpoint: asks the model again, with {@link CallTargets.Unknown unknown}
   * targets, for the virtual calls that may have implicit invocations and still have no targets.
   * Each call is asked once. Returns whether there were new implicit invocations.
   */
  private boolean implicitCallsWithoutTargets(
      Map<MethodSignature, Body> bodies, List<MethodPAGStmtVisitor.PendingVirtualCall> pending) {
    boolean added = false;
    for (CallSite site : implicitCallSitesWithoutTargets) {
      if (callTargetsAt(site.source(), site.stmt()).isEmpty()) {
        added |=
            addImplicitCalls(
                site.source(),
                bodies.get(site.source()),
                site.stmt(),
                pending,
                unknownTargetsContext);
      }
    }
    implicitCallSitesWithoutTargets.clear();
    return added;
  }

  /** The targets of the calls that {@code stmt} makes itself, see {@link ImplicitCallContext}. */
  private Set<MethodSignature> callTargetsAt(MethodSignature caller, InvokableStmt stmt) {
    if (!callGraph.containsMethod(caller)) return Set.of();
    MethodSubSignature subSignature =
        stmt.getInvokeExpr().orElseThrow().getMethodSignature().getSubSignature();
    Set<MethodSignature> targets = new HashSet<>();
    for (CallGraph.Call call : callGraph.callsFrom(caller)) {
      if (call.invokableStmt() == stmt
          && !call.isImplicit()
          && call.targetMethodSignature().getSubSignature().equals(subSignature)) {
        targets.add(call.targetMethodSignature());
      }
    }
    return targets;
  }

  /** The body of the method with the calls that the models make explicit; kept for later */
  private Body body(SootMethod method) {
    if (processedMethods.contains(method.getSignature())) {
      throw new IllegalStateException(
          "The body of "
              + method.getSignature()
              + " was processed already and must not be read again");
    }
    return unprocessedBodies.computeIfAbsent(
        method.getSignature(),
        k ->
            dynamicInvokeResolver.desugar(
                method, reflectionModel.resolve(method, method.getBody()), view));
  }

  /**
   * The body of the method in order to process it, which happens once. What calls need of it is
   * kept in {@link #boundaryNodes}, so the body itself is not needed afterwards.
   */
  private Body takeBody(SootMethod method) {
    boundaryNodes.of(method.getSignature());
    Body body = body(method);
    unprocessedBodies.remove(method.getSignature());
    processedMethods.add(method.getSignature());
    return body;
  }

  private void buildMethodPAG(
      SootMethod method, Map<MethodSignature, List<FunctionalObject>> functionalObjects) {
    if (!method.hasBody()) return;
    Body body = takeBody(method);
    MethodPAGStmtVisitor stmtVisitor =
        MethodPAGStmtVisitor.builder()
            .methodSignature(method.getSignature())
            .PAG(pag)
            .callGraph(callGraph)
            .view(view)
            .nodeFactory(nodeFactory)
            .pointsTo(incrementalAnalysis)
            .boundaryNodes(boundaryNodes)
            .stmts(body.getStmts())
            .reflectionModel(reflectionModel)
            .dynamicInvokeResolver(dynamicInvokeResolver)
            .functionalObjects(functionalObjects)
            .build();
    body.getStmts().forEach(stmt -> stmt.accept(stmtVisitor));
  }

  /**
   * On-the-fly call graph construction. The call graph starts empty (with just the entry points)
   * and grows as the points-to analysis discovers receivers at virtual call sites. Static and
   * special invocations are resolved at PAG-build time since their targets are determined by the
   * static type of the call.
   */
  private void solveOnTheFly() {
    MutableCallGraph cg = (MutableCallGraph) callGraph;
    Deque<MethodSignature> worklist = new ArrayDeque<>(callGraph.getEntryMethods());
    Set<MethodSignature> processed = new HashSet<>();
    Map<MethodSignature, MethodPAGStmtVisitor> visitors = new HashMap<>();
    List<MethodPAGStmtVisitor.PendingVirtualCall> pending = new ArrayList<>();
    Map<MethodSignature, Body> bodies = new HashMap<>();
    OnTheFlyCallGraph otfCallGraph =
        new OnTheFlyCallGraph(view, cg, worklist, callResolver, virtualCallResolver);
    ReflectiveCalls reflectiveCalls =
        sparkOptions.isTypesForInvoke()
            ? new ReflectiveCalls(
                view,
                nodeFactory,
                incrementalAnalysis,
                methodLookup,
                otfCallGraph,
                staticInitializerCalls::staticInitializersOf)
            : null;

    VirtualCalls virtualCalls = new VirtualCalls(this, otfCallGraph);

    boolean changed = true;
    while (changed) {
      changed = false;

      // 1. Build PAGs (and resolve direct invokes) for all newly-discovered methods.
      while (!worklist.isEmpty()) {
        MethodSignature sig = worklist.poll();
        if (!processed.add(sig)) continue;
        Optional<? extends SootMethod> methodOpt = view.getMethod(sig);
        if (methodOpt.isEmpty() || !methodOpt.get().hasBody()) continue;
        SootMethod method = methodOpt.get();
        // as in the call graph algorithms, before the body is visited
        CallFilter callFilter = otfCallGraph.callFilterOf(method);
        MethodPAGStmtVisitor visitor =
            MethodPAGStmtVisitor.builder()
                .methodSignature(sig)
                .PAG(pag)
                .callGraph(cg)
                .view(view)
                .nodeFactory(nodeFactory)
                .otfContext(
                    new MethodPAGStmtVisitor.OtfContext(
                        incrementalAnalysis, otfCallGraph, pending, methodLookup))
                .reflectionModel(reflectionModel)
                .dynamicInvokeResolver(dynamicInvokeResolver)
                .boundaryNodes(boundaryNodes)
                .build();
        visitors.put(sig, visitor);
        Body body = takeBody(method);
        body.getStmts().forEach(stmt -> stmt.accept(visitor));
        addStaticInitializerCalls(method, body, callFilter, otfCallGraph);
        for (Stmt stmt : body.getStmts()) {
          if (stmt.isInvokableStmt()
              && stmt.asInvokableStmt().getInvokeExpr().isPresent()
              && callFilter.resolves(stmt.asInvokableStmt())) {
            InvokableStmt call = stmt.asInvokableStmt();
            if (implicitCallModel.mayApply(implicitCallContext, call)) {
              bodies.put(sig, body);
              addImplicitCalls(sig, body, call, pending, implicitCallContext);
              if (virtualCall(call).isPresent()) {
                implicitCallSitesWithoutTargets.add(new CallSite(sig, call));
              }
            }
          }
        }
        if (reflectiveCalls != null) {
          reflectiveCalls.collect(sig, body, callFilter);
        }
        changed = true;
      }

      // 2. Bring points-to up to date with the edges added so far.
      incrementalAnalysis.propagate();

      // 3. Resolve the virtual calls on the objects that are new at their receivers.
      for (MethodPAGStmtVisitor.PendingVirtualCall call : pending) {
        InvokableStmt callSite = implicitCallSites.getOrDefault(call.stmt(), call.stmt());
        virtualCalls.add(call, callSite, visitors.get(call.srcSig()));
      }
      pending.clear();
      Set<CallSite> newTargets = new LinkedHashSet<>();
      changed |= virtualCalls.resolve(newTargets);

      // 4. Resolve reflective calls against current points-to results.
      if (reflectiveCalls != null && reflectiveCalls.resolve()) {
        changed = true;
      }

      // 5. Implicit call rules fire by the targets of a call: ask again for calls with new ones.
      for (CallSite site : newTargets) {
        if (implicitCallModel.mayApply(implicitCallContext, site.stmt())
            && addImplicitCalls(
                site.source(),
                bodies.get(site.source()),
                site.stmt(),
                pending,
                implicitCallContext)) {
          changed = true;
        }
      }

      // 6. At a fixpoint, calls still without targets have receivers that no analyzed code
      // creates, e.g. an executor from a library factory: ask with unknown targets once.
      if (!changed) {
        changed = implicitCallsWithoutTargets(bodies, pending);
      }
    }
  }

  /** The functional object of {@code o} if it answers the call {@code expr}, else null. */
  @Nullable FunctionalObject answeringFunctionalObject(
      AllocationNode o, AbstractInstanceInvokeExpr expr) {
    return o instanceof LambdaAllocationNode lambda
            && lambda
                .getFunctionalObject()
                .answers(expr.getMethodSignature(), view.getTypeHierarchy())
        ? lambda.getFunctionalObject()
        : null;
  }

  /** The method that the virtual or interface call {@code expr} runs on the object {@code o}. */
  Optional<MethodSignature> target(AllocationNode o, AbstractInstanceInvokeExpr expr) {
    FunctionalObject fo = answeringFunctionalObject(o, expr);
    return fo != null
        ? Optional.of(fo.dispatchedImplementation(view))
        : dispatch(o.getType(), expr.getBase().getType(), expr.getMethodSignature());
  }

  /**
   * The call graph that the solved points-to sets give, like Soot builds after a SPARK run without
   * an on-the-fly call graph: the calls of the call graph the PAG was built on, without the virtual
   * and interface calls that no object the receiver points to dispatches to (for an implicit call,
   * the receiver of its invocation), and only the methods that stay reachable from the entry
   * methods. The other calls, e.g. static calls and calls to static initializers, are kept.
   */
  CallGraph pointsToCallGraph(PointsToAnalysis pta) {
    List<MethodSignature> entryMethods = callGraph.getEntryMethods();
    GraphBasedCallGraph result = new GraphBasedCallGraph(new ArrayList<>(entryMethods));
    Deque<MethodSignature> worklist = new ArrayDeque<>();
    for (MethodSignature entryMethod : entryMethods) {
      if (callGraph.containsMethod(entryMethod) && !result.containsMethod(entryMethod)) {
        result.addMethod(entryMethod);
        worklist.add(entryMethod);
      }
    }
    Map<CallSite, Set<MethodSignature>> virtualTargets = new HashMap<>();
    Map<AbstractInstanceInvokeExpr, Set<MethodSignature>> implicitTargets = new IdentityHashMap<>();
    while (!worklist.isEmpty()) {
      MethodSignature source = worklist.poll();
      for (CallGraph.Call call : callGraph.callsFrom(source)) {
        MethodSignature target = call.targetMethodSignature();
        if (call.isImplicit()) {
          // kept by the objects that the receiver of its invocation points to
          if (!implicitTargets
              .computeIfAbsent(
                  call.implicitInvocation(), invocation -> virtualTargets(pta, source, invocation))
              .contains(target)) {
            continue;
          }
        } else {
          InvokableStmt stmt = call.invokableStmt();
          Optional<AbstractInstanceInvokeExpr> virtualCall = virtualCall(stmt);
          if (virtualCall.isPresent()
              && !virtualTargets
                  .computeIfAbsent(
                      new CallSite(source, stmt),
                      site -> virtualTargets(pta, source, virtualCall.get()))
                  .contains(target)) {
            continue;
          }
        }
        if (!result.containsMethod(target)) {
          result.addMethod(target);
          worklist.add(target);
        }
        result.addCallIfAbsent(call);
      }
    }
    return result;
  }

  private static Optional<AbstractInstanceInvokeExpr> virtualCall(InvokableStmt stmt) {
    return stmt.getInvokeExpr()
        .filter(e -> e instanceof JVirtualInvokeExpr || e instanceof JInterfaceInvokeExpr)
        .map(AbstractInstanceInvokeExpr.class::cast);
  }

  private Set<MethodSignature> virtualTargets(
      PointsToAnalysis pta, MethodSignature source, AbstractInstanceInvokeExpr expr) {
    Set<MethodSignature> targets = new HashSet<>();
    for (AllocationNode o : pta.reachingObjects(expr.getBase(), source)) {
      target(o, expr).ifPresent(targets::add);
    }
    return targets;
  }

  record CallSite(MethodSignature source, InvokableStmt stmt) {}

  /**
   * OTF mode: adds the calls to the static initializers that the statements of the method trigger,
   * e.g. accessing a static field, as the call graph algorithms do.
   */
  private void addStaticInitializerCalls(
      SootMethod method, Body body, CallFilter callFilter, OnTheFlyCallGraph otfCallGraph) {
    for (CallGraph.Call call : staticInitializerCalls.of(method, body, callFilter).values()) {
      otfCallGraph.addAdmittedCall(call);
    }
  }

  /**
   * Resolves a virtual / interface call given the runtime type of the receiver and the static type
   * of the receiver local, which the receiver must fit.
   */
  Optional<MethodSignature> dispatch(Type allocType, Type declaredType, MethodSignature calledSig) {
    if (allocType instanceof ArrayType) {
      // an array runs the methods of java.lang.Object
      allocType = view.getIdentifierFactory().getClassType("java.lang.Object");
    }
    if (!(allocType instanceof ClassType ct)) return Optional.empty();
    // resolves calledSig, then selects the method the receiver class runs; cached
    return methodLookup.dispatch(ct, declaredType, calledSig).map(SootMethod::getSignature);
  }
}
