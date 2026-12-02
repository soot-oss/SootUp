package sootup.callgraph;

/*-
 * #%L
 * Soot - a J*va Optimization Framework
 * %%
 * Copyright (C) 2019-2022 Christian Brüggemann, Ben Hermann, Markus Schmidt, Jonas Klauke and others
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

import com.google.common.collect.ArrayListMultimap;
import com.google.common.collect.HashBasedTable;
import com.google.common.collect.Table;
import java.util.*;
import java.util.function.BiConsumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.NonNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import sootup.callgraph.CallGraph.Call;
import sootup.callgraph.implicit.CallTargets;
import sootup.callgraph.implicit.ImplicitCallContext;
import sootup.callgraph.implicit.ImplicitCallModel;
import sootup.callgraph.invokedynamic.DynamicInvokeResolver;
import sootup.callgraph.invokedynamic.DynamicInvokeTarget;
import sootup.callgraph.invokedynamic.FunctionalObject;
import sootup.callgraph.reflection.ReflectionModel;
import sootup.callgraph.scope.CallFilter;
import sootup.callgraph.scope.CallResolver;
import sootup.callgraph.scope.DefaultCallResolver;
import sootup.callgraph.scope.ExplorationVerdict;
import sootup.callgraph.scope.VirtualCallResolver;
import sootup.core.IdentifierFactory;
import sootup.core.graph.BasicBlock;
import sootup.core.graph.ControlFlowGraph;
import sootup.core.jimple.common.Value;
import sootup.core.jimple.common.expr.AbstractInstanceInvokeExpr;
import sootup.core.jimple.common.expr.AbstractInvokeExpr;
import sootup.core.jimple.common.expr.JDynamicInvokeExpr;
import sootup.core.jimple.common.expr.JInterfaceInvokeExpr;
import sootup.core.jimple.common.expr.JSpecialInvokeExpr;
import sootup.core.jimple.common.expr.JStaticInvokeExpr;
import sootup.core.jimple.common.ref.JStaticFieldRef;
import sootup.core.jimple.common.stmt.InvokableStmt;
import sootup.core.jimple.common.stmt.JAssignStmt;
import sootup.core.jimple.common.stmt.JInvokeStmt;
import sootup.core.jimple.common.stmt.Stmt;
import sootup.core.model.Body;
import sootup.core.model.Method;
import sootup.core.model.SootClass;
import sootup.core.model.SootMethod;
import sootup.core.signatures.MethodSignature;
import sootup.core.signatures.MethodSubSignature;
import sootup.core.typehierarchy.TypeHierarchy;
import sootup.core.types.ClassType;
import sootup.core.views.View;

/**
 * The AbstractCallGraphAlgorithm class is the super class of all call graph algorithm. It provides
 * basic methods used in all call graph algorithm. It is abstract since it has no implemented
 * functionality to resolve method calls because it is decided by the applied call graph algorithm
 */
public abstract class AbstractCallGraphAlgorithm implements CallGraphAlgorithm {

  private static final Logger logger = LoggerFactory.getLogger(AbstractCallGraphAlgorithm.class);

  /** The view providing access to all classes and type hierarchy. */
  @NonNull protected final View view;

  /** The type hierarchy derived from the view. */
  @NonNull protected final TypeHierarchy typeHierarchy;

  /** Cached JVM method lookup, see {@link MethodLookup}. */
  @NonNull protected final MethodLookup methodLookup;

  /** The class type for java.lang.Thread, used for thread start call edge handling. */
  @NonNull protected final ClassType threadType;

  /** Controls which statements' calls are resolved and expanded at all (pre-dispatch). */
  @NonNull private final CallResolver callResolver;

  /** Controls which resolved dynamic-dispatch candidates are admitted/expanded (post-dispatch). */
  @NonNull private final VirtualCallResolver virtualCallResolver;

  /**
   * Whether each entry point's declaring-class {@code <clinit>} is eagerly seeded as a root before
   * traversal starts, independently of whether any statement actually triggers it.
   */
  private final boolean seedEntryPointClinits;

  /** Makes reflective calls explicit in the bodies this algorithm inspects. */
  @NonNull private final ReflectionModel reflectionModel;

  /** Decides the targets of invokedynamic call sites. */
  @NonNull private final DynamicInvokeResolver dynamicInvokeResolver;

  /** Lambdas / method references created by the methods processed so far. */
  @NonNull private List<FunctionalObject> functionalObjects = new ArrayList<>();

  /**
   * Interface calls processed so far, by called sub-signature - a lambda discovered later still
   * reaches them (like RTA's ignored calls).
   */
  @NonNull private Map<MethodSubSignature, List<InterfaceCall>> interfaceCalls = new HashMap<>();

  private record InterfaceCall(SootMethod source, InvokableStmt stmt, MethodSignature called) {}

  /** Models the calls that methods perform implicitly. */
  @NonNull private final ImplicitCallModel implicitCallModel;

  /**
   * The call statements that cause implicit invocations. Implicit invocations are resolved as
   * synthetic statements, but their edges are attributed to the statement that causes them.
   */
  @NonNull
  private final Map<InvokableStmt, InvokableStmt> implicitCallSites = new IdentityHashMap<>();

  /**
   * The virtual call statements that may have implicit invocations, in order, until the work list
   * is done: those still without targets then are asked again with unknown targets.
   */
  @NonNull
  private final Map<InvokableStmt, SootMethod> implicitCallSitesWithoutTargets =
      new LinkedHashMap<>();

  /** Creates a new call graph algorithm using the given view. */
  protected AbstractCallGraphAlgorithm(@NonNull View view) {
    this(view, new DefaultCallResolver(view), VirtualCallResolver.all());
  }

  /**
   * Creates a new call graph algorithm using the given view and a custom {@link CallResolver} to
   * control which statements' calls are excluded from call graph expansion.
   */
  protected AbstractCallGraphAlgorithm(@NonNull View view, @NonNull CallResolver callResolver) {
    this(view, callResolver, VirtualCallResolver.all());
  }

  /**
   * Creates a new call graph algorithm using the given view and a custom {@link
   * VirtualCallResolver} to control which resolved dynamic-dispatch candidates are admitted and
   * expanded.
   */
  protected AbstractCallGraphAlgorithm(
      @NonNull View view, @NonNull VirtualCallResolver virtualCallResolver) {
    this(view, new DefaultCallResolver(view), virtualCallResolver);
  }

  /**
   * Creates a new call graph algorithm using the given view and custom {@link CallResolver} and
   * {@link VirtualCallResolver} to control which classes/methods are excluded from call graph
   * expansion. Entry points' declaring-class {@code <clinit>}s are eagerly seeded (see {@link
   * #AbstractCallGraphAlgorithm(View, CallResolver, VirtualCallResolver, boolean)}).
   */
  protected AbstractCallGraphAlgorithm(
      @NonNull View view,
      @NonNull CallResolver callResolver,
      @NonNull VirtualCallResolver virtualCallResolver) {
    this(view, callResolver, virtualCallResolver, true);
  }

  /**
   * Creates a new call graph algorithm using the given view, custom {@link CallResolver} and {@link
   * VirtualCallResolver}, and controls whether each entry point's declaring-class {@code <clinit>}
   * is eagerly seeded as a root before traversal starts.
   *
   * <p>Combined with a {@link VirtualCallResolver} that governs {@code <clinit>} admission during
   * traversal (see {@link sootup.callgraph.scope.SuppressClinitCallResolver}, {@link
   * sootup.callgraph.scope.AppOnlyClinitCallResolver}), these two knobs reproduce Soot/Qilin's four
   * classic static-initializer handling modes:
   *
   * <ul>
   *   <li><b>FULL</b> - {@code seedEntryPointClinits=true} + {@code new
   *       SuppressClinitCallResolver(view)}: only entry points' own {@code <clinit>}s are modeled,
   *       nothing discovered elsewhere during traversal.
   *   <li><b>ON_THE_FLY</b> - {@code seedEntryPointClinits=false} + {@link
   *       VirtualCallResolver#all()}: no upfront seeding, every {@code <clinit>} triggered during
   *       traversal is modeled as it's discovered.
   *   <li><b>APP</b> - {@code seedEntryPointClinits=false} + {@code new
   *       AppOnlyClinitCallResolver(view)}: like {@code ON_THE_FLY}, but {@code <clinit>}s of
   *       library classes are not modeled.
   *   <li><b>NONE</b> - {@code seedEntryPointClinits=false} + {@code new
   *       SuppressClinitCallResolver(view)}: no {@code <clinit>} call is modeled at all.
   * </ul>
   *
   * The other constructors default to {@code seedEntryPointClinits=true} with an admit-all {@link
   * VirtualCallResolver}, which is the union of {@code FULL}'s eager seeding and {@code
   * ON_THE_FLY}'s full discovery - SootUp's historical, always-on behavior - rather than any single
   * one of the four modes above.
   */
  protected AbstractCallGraphAlgorithm(
      @NonNull View view,
      @NonNull CallResolver callResolver,
      @NonNull VirtualCallResolver virtualCallResolver,
      boolean seedEntryPointClinits) {
    this(
        view,
        callResolver,
        virtualCallResolver,
        seedEntryPointClinits,
        ReflectionModel.none(),
        DynamicInvokeResolver.bootstrapMethodHandles());
  }

  /**
   * Like {@link #AbstractCallGraphAlgorithm(View, CallResolver, VirtualCallResolver, boolean)},
   * plus a {@link ReflectionModel} rewriting each inspected body so resolved reflective calls
   * become plain call edges.
   */
  protected AbstractCallGraphAlgorithm(
      @NonNull View view,
      @NonNull CallResolver callResolver,
      @NonNull VirtualCallResolver virtualCallResolver,
      boolean seedEntryPointClinits,
      @NonNull ReflectionModel reflectionModel) {
    this(
        view,
        callResolver,
        virtualCallResolver,
        seedEntryPointClinits,
        reflectionModel,
        DynamicInvokeResolver.bootstrapMethodHandles());
  }

  /**
   * Like {@link #AbstractCallGraphAlgorithm(View, CallResolver, VirtualCallResolver, boolean)},
   * plus a {@link DynamicInvokeResolver} deciding the targets of invokedynamic call sites.
   */
  protected AbstractCallGraphAlgorithm(
      @NonNull View view,
      @NonNull CallResolver callResolver,
      @NonNull VirtualCallResolver virtualCallResolver,
      boolean seedEntryPointClinits,
      @NonNull DynamicInvokeResolver dynamicInvokeResolver) {
    this(
        view,
        callResolver,
        virtualCallResolver,
        seedEntryPointClinits,
        ReflectionModel.none(),
        dynamicInvokeResolver);
  }

  /**
   * Widest constructor: a {@link ReflectionModel} rewriting each inspected body so resolved
   * reflective calls become plain call edges, and a {@link DynamicInvokeResolver} deciding the
   * targets of invokedynamic call sites.
   */
  protected AbstractCallGraphAlgorithm(
      @NonNull View view,
      @NonNull CallResolver callResolver,
      @NonNull VirtualCallResolver virtualCallResolver,
      boolean seedEntryPointClinits,
      @NonNull ReflectionModel reflectionModel,
      @NonNull DynamicInvokeResolver dynamicInvokeResolver) {
    this(
        view,
        callResolver,
        virtualCallResolver,
        seedEntryPointClinits,
        reflectionModel,
        dynamicInvokeResolver,
        ImplicitCallModel.threadStart());
  }

  /**
   * Widest constructor: like {@link #AbstractCallGraphAlgorithm(View, CallResolver,
   * VirtualCallResolver, boolean, ReflectionModel, DynamicInvokeResolver)}, plus an {@link
   * ImplicitCallModel} for calls that methods perform implicitly, e.g. {@code Thread.start()}
   * calling {@code run()}. The other constructors use {@link ImplicitCallModel#threadStart()}.
   */
  protected AbstractCallGraphAlgorithm(
      @NonNull View view,
      @NonNull CallResolver callResolver,
      @NonNull VirtualCallResolver virtualCallResolver,
      boolean seedEntryPointClinits,
      @NonNull ReflectionModel reflectionModel,
      @NonNull DynamicInvokeResolver dynamicInvokeResolver,
      @NonNull ImplicitCallModel implicitCallModel) {
    this.implicitCallModel = implicitCallModel;
    this.view = view;
    this.typeHierarchy = view.getTypeHierarchy();
    this.methodLookup = new MethodLookup(view);
    this.threadType = view.getIdentifierFactory().getClassType("java.lang.Thread");
    this.callResolver = callResolver;
    this.virtualCallResolver = virtualCallResolver;
    this.seedEntryPointClinits = seedEntryPointClinits;
    this.reflectionModel = reflectionModel;
    this.dynamicInvokeResolver = dynamicInvokeResolver;
  }

  /**
   * Body of {@code method} as the algorithm sees it: the stored body, rewritten by the configured
   * {@link ReflectionModel}. {@code method} must have a body.
   */
  @NonNull
  protected Body getBody(@NonNull SootMethod method) {
    return dynamicInvokeResolver.desugar(
        method, reflectionModel.resolve(method, method.getBody()), view);
  }

  /**
   * This method starts the construction of the call graph algorithm. It initializes the needed
   * objects for the call graph generation and calls processWorkList method.
   *
   * @param entryPoints a list of method signatures that will be added to the work list in the call
   *     graph generation.
   * @return the complete constructed call graph starting from the entry methods.
   */
  @NonNull
  final CallGraph constructCompleteCallGraph(List<MethodSignature> entryPoints) {
    Deque<MethodSignature> workList = new ArrayDeque<>(entryPoints);
    Set<MethodSignature> processed = new HashSet<>();
    functionalObjects = new ArrayList<>();
    interfaceCalls = new HashMap<>();

    // find additional entry points
    List<MethodSignature> clinits =
        seedEntryPointClinits ? getClinitFromEntryPoints(entryPoints) : Collections.emptyList();

    workList.addAll(clinits);
    MutableCallGraph cg = initializeCallGraph(entryPoints, clinits);

    processWorkList(new Frontier(workList, processed), cg);
    return cg;
  }

  /**
   * Bundles the mutable work-list state threaded through call graph construction: methods still to
   * process, methods already processed, and methods that have been added to the graph only as the
   * target of {@link ExplorationVerdict#STOP_AFTER_CALL} edges so far (discovered, but not yet
   * queued for expansion). A method is promoted from {@code notYetExpanded} into {@code workList}
   * the moment any edge admits it with {@link ExplorationVerdict#EXPLORE_METHOD}, so expansion is
   * the logical OR across all incoming edges seen so far, not "whichever edge discovers it first."
   */
  private static final class Frontier {
    @NonNull private final Deque<MethodSignature> workList;
    @NonNull private final Set<MethodSignature> processed;
    @NonNull private final Set<MethodSignature> notYetExpanded = new HashSet<>();

    private Frontier(
        @NonNull Deque<MethodSignature> workList, @NonNull Set<MethodSignature> processed) {
      this.workList = workList;
      this.processed = processed;
    }
  }

  /**
   * This method creates the mutable call graph which is used in the call graph algorithm. Overwrite
   * it to change the used mutable call graph
   *
   * @param entryPoints the initial entry point method signatures
   * @param clinits the static initializer signatures to include as roots
   * @return the initialized call graph used in the call graph algorithm
   */
  protected MutableCallGraph initializeCallGraph(
      List<MethodSignature> entryPoints, List<MethodSignature> clinits) {
    ArrayList<MethodSignature> rootSignatures = new ArrayList<>(entryPoints);
    rootSignatures.addAll(clinits);
    return new GraphBasedCallGraph(rootSignatures);
  }

  /**
   * This method returns a list of static initializers that should be considered by the given entry
   * points
   *
   * @param entryPoints the entry points of the call graph algorithm
   * @return the list of static initializer signatures for the entry point classes
   */
  protected List<MethodSignature> getClinitFromEntryPoints(List<MethodSignature> entryPoints) {
    return entryPoints.stream()
        .map(
            methodSignature ->
                getSignatureOfImplementedStaticInitializer(methodSignature.getDeclClassType()))
        .filter(Optional::isPresent)
        .map(Optional::get)
        .collect(Collectors.toList());
  }

  private Optional<MethodSignature> getSignatureOfImplementedStaticInitializer(
      ClassType classType) {
    return view.getMethod(view.getIdentifierFactory().getStaticInitializerSignature(classType))
        .map(SootMethod::getSignature);
  }

  /**
   * Processes all entries in the <code>workList</code>, skipping those present in <code>processed
   * </code>, adding call edges to the graph. Newly discovered methods are added to the <code>
   * workList</code> and processed as well. <code>cg</code> is updated accordingly. The method
   * postProcessingMethod is called after a method is processed in the <code>workList</code>.
   *
   * @param frontier bundles the work list of methods still to process, the set of already processed
   *     methods, and the set of methods discovered only via non-expanding edges so far.
   * @param cg the call graph object that is filled with the found methods and call edges.
   */
  final void processWorkList(Frontier frontier, MutableCallGraph cg) {
    do {
      processMethods(frontier, cg);
      // the work list is done: calls still without targets have receivers that no processed code
      // creates, which can make implicit calls reach new methods
    } while (implicitCallsWithoutTargets(cg, frontier));
  }

  /** Processes the methods of the work list until it is empty. */
  private void processMethods(Frontier frontier, MutableCallGraph cg) {
    while (!frontier.workList.isEmpty()) {
      MethodSignature currentMethodSignature = frontier.workList.pop();
      // skip if already processed
      if (frontier.processed.contains(currentMethodSignature)) {
        continue;
      }

      SootClass currentClass =
          view.getClass(currentMethodSignature.getDeclClassType()).orElse(null);
      if (currentClass == null) {
        continue;
      }

      // perform pre-processing if needed
      preProcessingMethod(currentMethodSignature, frontier.workList, cg);

      // process the method
      if (!cg.containsMethod(currentMethodSignature)) {
        cg.addMethod(currentMethodSignature);
      }

      // transform the method signature to the actual SootMethod
      currentClass
          .getMethod(currentMethodSignature.getSubSignature())
          .ifPresent(
              currentMethod -> {
                if (!currentMethod.hasBody()) {
                  return;
                }
                CallFilter calls = callResolver.tryAdvanceMethod(currentMethod);
                // a method whose calls are all excluded is not loaded only to exclude each of them
                if (calls.resolvesNone()) {
                  return;
                }
                // get all call targets of invocations in the method body
                resolveAllCallsFromSourceMethod(currentMethod, calls, cg, frontier);

                // get all call targets of implicit edges in the method body
                resolveAllImplicitCallsFromSourceMethod(currentMethod, calls, cg, frontier);
              });

      // set method as processed
      frontier.processed.add(currentMethodSignature);

      // perform post-processing if needed
      postProcessingMethod(currentMethodSignature, frontier.workList, cg);
    }
  }

  /**
   * Adds the defined call to the given call graph, always expanding the target if newly discovered.
   * If the source or target method was added as vertex to the call graph, they will be added to the
   * worklist.
   *
   * @param source the method signature of the caller
   * @param target the method signature of the callee
   * @param invokeStmt the stmt causing the call
   * @param cg the call graph that will be updated
   * @param frontier the work-list state that will be updated
   */
  protected void addCallToCG(
      @NonNull MethodSignature source,
      @NonNull MethodSignature target,
      @NonNull InvokableStmt invokeStmt,
      @NonNull MutableCallGraph cg,
      @NonNull Frontier frontier) {
    addCallToCG(source, target, invokeStmt, cg, frontier, true);
  }

  /**
   * Adds the defined call to the given call graph. If the source method was added as vertex to the
   * call graph, it will be added to the worklist. The target is added to the worklist for expansion
   * only if {@code expandTarget} is {@code true}; otherwise it is added to the graph as a node (and
   * the edge is added) but left unexpanded unless a later call promotes it (see {@link
   * Frontier#notYetExpanded}).
   *
   * @param source the method signature of the caller
   * @param target the method signature of the callee
   * @param invokeStmt the stmt causing the call
   * @param cg the call graph that will be updated
   * @param frontier the work-list state that will be updated
   * @param expandTarget whether the target should be queued for expansion
   */
  private void addCallToCG(
      @NonNull MethodSignature source,
      @NonNull MethodSignature target,
      @NonNull InvokableStmt invokeStmt,
      @NonNull MutableCallGraph cg,
      @NonNull Frontier frontier,
      boolean expandTarget) {
    if (!cg.containsMethod(source)) {
      cg.addMethod(source);
      frontier.workList.push(source);
    }
    if (!cg.containsMethod(target)) {
      cg.addMethod(target);
      if (expandTarget) {
        frontier.workList.push(target);
      } else {
        frontier.notYetExpanded.add(target);
      }
    } else if (expandTarget && frontier.notYetExpanded.remove(target)) {
      // promotion: an earlier edge left this target unexpanded, but this edge wants it expanded
      frontier.workList.push(target);
    }
    cg.addCallIfAbsent(callOf(source, target, invokeStmt));
  }

  /**
   * Adds the defined call to the given call graph. If the source or target method was added as
   * vertex to the call graph, they will be added to the worklist
   *
   * @param call the call that should be added to the call graph
   * @param cg the call graph that will be updated
   * @param frontier the work-list state that will be updated
   */
  protected void addCallToCG(
      @NonNull Call call, @NonNull MutableCallGraph cg, @NonNull Frontier frontier) {
    addCallToCG(
        call.sourceMethodSignature(),
        call.targetMethodSignature(),
        call.invokableStmt(),
        cg,
        frontier);
  }

  /**
   * Adds the defined call to the given call graph, always expanding the target if newly discovered.
   * Overload for call sites that only have access to the raw worklist (e.g. {@code
   * preProcessingMethod}/{@code postProcessingMethod} overrides, whose signature is fixed by the
   * abstract contract) rather than the internal {@link Frontier}. Calls added this way bypass the
   * {@link Frontier#notYetExpanded} promotion bookkeeping, matching their prior behavior.
   *
   * @param call the call that should be added to the call graph
   * @param cg the call graph that will be updated
   * @param workList the worklist in which the method signature of newly added vertexes will be
   *     added
   */
  protected void addCallToCG(
      @NonNull Call call, @NonNull MutableCallGraph cg, @NonNull Deque<MethodSignature> workList) {
    MethodSignature source = call.sourceMethodSignature();
    MethodSignature target = call.targetMethodSignature();
    InvokableStmt invokeStmt = call.invokableStmt();
    if (!cg.containsMethod(source)) {
      cg.addMethod(source);
      workList.push(source);
    }
    if (!cg.containsMethod(target)) {
      cg.addMethod(target);
      workList.push(target);
    }
    cg.addCallIfAbsent(callOf(source, target, invokeStmt));
  }

  /**
   * This method resolves all calls from a given source method. resolveCall is called for each
   * invokable statements in the body of the source method that is implemented in the corresponding
   * call graph algorithm. If new methods will be added as vertexes in the call graph, the work list
   * will be updated
   *
   * @param sourceMethod this signature is used to access the statements contained method body of
   *     the specified method
   * @param calls the statements whose calls are resolved
   * @param cg the call graph that will receive the found calls
   * @param frontier the work-list state that will be updated with found target methods
   */
  protected void resolveAllCallsFromSourceMethod(
      @NonNull SootMethod sourceMethod,
      @NonNull CallFilter calls,
      @NonNull MutableCallGraph cg,
      @NonNull Frontier frontier) {
    Body body = getBody(sourceMethod);
    for (Stmt stmt : body.getStmts()) {
      FunctionalObject.of(stmt, dynamicInvokeResolver, view)
          .ifPresent(fo -> addFunctionalObject(sourceMethod, fo, cg, frontier));
    }
    body.getStmts().stream()
        .filter(Stmt::isInvokableStmt)
        .map(Stmt::asInvokableStmt)
        .forEach(
            stmt -> {
              if (!calls.resolves(stmt)) {
                return;
              }
              resolveCall(sourceMethod, stmt)
                  .forEach(
                      targetMethod ->
                          addResolvedCall(sourceMethod, targetMethod, stmt, cg, frontier));
              resolveFunctionalObjectCalls(sourceMethod, stmt, cg, frontier);
            });
  }

  /**
   * Registers a lambda created in {@code creator} and connects the interface calls seen so far that
   * it answers.
   */
  private void addFunctionalObject(
      @NonNull SootMethod creator,
      @NonNull FunctionalObject fo,
      @NonNull MutableCallGraph cg,
      @NonNull Frontier frontier) {
    if (functionalObjects.contains(fo)) {
      return;
    }
    functionalObjects.add(fo);
    onFunctionalObject(creator, fo, cg, frontier.workList);
    MethodSignature implementation = fo.dispatchedImplementation(view);
    Stream.concat(Stream.of(fo.sam()), fo.bridges().stream())
        .flatMap(subSig -> interfaceCalls.getOrDefault(subSig, List.of()).stream())
        .filter(call -> fo.answers(call.called(), typeHierarchy))
        .toList()
        .forEach(call -> addResolvedCall(call.source(), implementation, call.stmt(), cg, frontier));
  }

  /** Hook: a lambda created in {@code creator} was discovered. */
  protected void onFunctionalObject(
      @NonNull SootMethod creator,
      @NonNull FunctionalObject fo,
      @NonNull MutableCallGraph cg,
      @NonNull Deque<MethodSignature> workList) {}

  /**
   * An interface call reaches the implementation of every known lambda it {@link
   * FunctionalObject#answers}; it is remembered for lambdas discovered later.
   */
  private void resolveFunctionalObjectCalls(
      @NonNull SootMethod sourceMethod,
      @NonNull InvokableStmt stmt,
      @NonNull MutableCallGraph cg,
      @NonNull Frontier frontier) {
    // a functional method is declared by an interface, so it is called via invokeinterface
    Optional<AbstractInvokeExpr> invokeExpr = stmt.getInvokeExpr();
    if (invokeExpr.isEmpty() || !(invokeExpr.get() instanceof JInterfaceInvokeExpr)) {
      return;
    }
    MethodSignature called = invokeExpr.get().getMethodSignature();
    interfaceCalls
        .computeIfAbsent(called.getSubSignature(), k -> new ArrayList<>())
        .add(new InterfaceCall(sourceMethod, stmt, called));
    for (FunctionalObject fo : List.copyOf(functionalObjects)) {
      if (fo.answers(called, typeHierarchy)) {
        addResolvedCall(sourceMethod, fo.dispatchedImplementation(view), stmt, cg, frontier);
      }
    }
  }

  /**
   * Applies {@link VirtualCallResolver#tryAdvanceCall(SootMethod, MethodSignature, InvokableStmt)}
   * to a single dynamic-dispatch candidate resolved for the given statement, and adds the resulting
   * edge to the call graph unless the verdict is {@link ExplorationVerdict#STOP}.
   *
   * @param sourceMethod the caller method
   * @param targetMethod the resolved dynamic-dispatch candidate
   * @param stmt the invokable statement causing the call
   * @param cg the call graph that will receive the found call
   * @param frontier the work-list state that will be updated
   */
  private void addResolvedCall(
      @NonNull SootMethod sourceMethod,
      @NonNull MethodSignature targetMethod,
      @NonNull InvokableStmt stmt,
      @NonNull MutableCallGraph cg,
      @NonNull Frontier frontier) {
    ExplorationVerdict verdict =
        virtualCallResolver.tryAdvanceCall(sourceMethod, targetMethod, callSiteOf(stmt));
    if (verdict == ExplorationVerdict.STOP) {
      return;
    }
    addCallToCG(
        sourceMethod.getSignature(),
        targetMethod,
        stmt,
        cg,
        frontier,
        verdict == ExplorationVerdict.EXPLORE_METHOD);
  }

  /**
   * Resolves the calls that the given source method performs implicitly according to the {@link
   * ImplicitCallModel}, e.g. {@code Thread.start()} calling {@code run()}. The edges are attributed
   * to the call statements that cause them.
   *
   * @param sourceMethod the inspected source method
   * @param calls the statements whose calls are resolved
   * @param cg implicit calls will be added to the call graph
   * @param frontier new target methods will be added to the work list
   */
  protected void implicitCalls(
      @NonNull SootMethod sourceMethod,
      @NonNull CallFilter calls,
      @NonNull MutableCallGraph cg,
      @NonNull Frontier frontier) {
    Body body = getBody(sourceMethod);
    for (Stmt stmt : body.getStmts()) {
      if (!stmt.isInvokableStmt()) {
        continue;
      }
      InvokableStmt invokableStmt = stmt.asInvokableStmt();
      if (!calls.resolves(invokableStmt)) {
        continue;
      }
      implicitCallsAt(
          sourceMethod,
          body,
          invokableStmt,
          cg,
          (implicitStmt, target) ->
              addResolvedCall(sourceMethod, target, implicitStmt, cg, frontier));
    }
  }

  /**
   * Applies the {@link ImplicitCallModel} to a call statement whose call got new targets after its
   * method was processed, e.g. in RTA when a class of its receiver is instantiated: the implicit
   * calls depend on the targets of the call.
   *
   * @param caller the method that contains the statement
   * @param stmt the call statement
   * @param cg the call graph, which has the call's targets
   * @param workList new target methods will be added to the work list
   */
  protected void reapplyImplicitCalls(
      @NonNull MethodSignature caller,
      @NonNull InvokableStmt stmt,
      @NonNull MutableCallGraph cg,
      @NonNull Deque<MethodSignature> workList) {
    if (implicitCallSites.containsKey(stmt)) {
      // an implicit invocation itself
      return;
    }
    view.getMethod(caller)
        .filter(SootMethod::hasBody)
        .ifPresent(
            method ->
                implicitCallsAt(
                    method,
                    getBody(method),
                    stmt,
                    cg,
                    (implicitStmt, target) ->
                        addCallToCG(new Call(caller, target, implicitStmt), cg, workList)));
  }

  /**
   * Resolves the implicit invocations of a call statement and passes each target, with the
   * synthetic statement of its invocation, to {@code add}
   */
  private void implicitCallsAt(
      @NonNull SootMethod sourceMethod,
      @NonNull Body body,
      @NonNull InvokableStmt invokableStmt,
      @NonNull MutableCallGraph cg,
      @NonNull BiConsumer<InvokableStmt, MethodSignature> add) {
    ImplicitCallContext context =
        ImplicitCallContext.of(
            methodLookup,
            this::isAnalyzed,
            (caller, stmt) -> CallTargets.known(callTargetsAt(cg, caller, stmt)));
    if (isVirtualCall(invokableStmt)
        && implicitCallModel.mayApply(context, invokableStmt)
        && !implicitCallSitesWithoutTargets.containsKey(invokableStmt)) {
      implicitCallSitesWithoutTargets.put(invokableStmt, sourceMethod);
    }
    resolveImplicitCalls(sourceMethod, body, invokableStmt, context, add);
  }

  /** Resolves the implicit invocations that the model gives the statement in the context */
  private void resolveImplicitCalls(
      @NonNull SootMethod sourceMethod,
      @NonNull Body body,
      @NonNull InvokableStmt invokableStmt,
      @NonNull ImplicitCallContext context,
      @NonNull BiConsumer<InvokableStmt, MethodSignature> add) {
    for (AbstractInstanceInvokeExpr implicitInvoke :
        implicitCallModel.resolve(context, body, invokableStmt)) {
      InvokableStmt implicitStmt = new JInvokeStmt(implicitInvoke, invokableStmt.getPositionInfo());
      implicitCallSites.put(implicitStmt, invokableStmt);
      resolveCall(sourceMethod, implicitStmt)
          .forEach(
              target -> {
                if (view.getMethod(target).isPresent()) {
                  add.accept(implicitStmt, target);
                }
              });
    }
  }

  /**
   * Asks the model once more, with {@link CallTargets.Unknown unknown} targets, for the virtual
   * calls that may have implicit invocations and still have no targets when the work list is done:
   * their receivers are created by code that this algorithm does not analyze.
   *
   * @return whether new methods were added to the work list
   */
  private boolean implicitCallsWithoutTargets(MutableCallGraph cg, Frontier frontier) {
    ImplicitCallContext unknownTargets =
        ImplicitCallContext.of(
            methodLookup, this::isAnalyzed, (caller, stmt) -> CallTargets.unknown());
    List<Map.Entry<InvokableStmt, SootMethod>> sites =
        new ArrayList<>(implicitCallSitesWithoutTargets.entrySet());
    for (Map.Entry<InvokableStmt, SootMethod> site : sites) {
      InvokableStmt stmt = site.getKey();
      SootMethod sourceMethod = site.getValue();
      if (implicitCallSitesWithoutTargets.remove(stmt) == null
          || !callTargetsAt(cg, sourceMethod.getSignature(), stmt).isEmpty()) {
        continue;
      }
      resolveImplicitCalls(
          sourceMethod,
          getBody(sourceMethod),
          stmt,
          unknownTargets,
          (implicitStmt, target) ->
              addResolvedCall(sourceMethod, target, implicitStmt, cg, frontier));
    }
    return !frontier.workList.isEmpty();
  }

  /** Whether the statement makes a virtual or interface call */
  private static boolean isVirtualCall(@NonNull InvokableStmt stmt) {
    return stmt.getInvokeExpr()
        .filter(e -> e instanceof AbstractInstanceInvokeExpr && !(e instanceof JSpecialInvokeExpr))
        .isPresent();
  }

  /**
   * The targets that the call graph has for the call at {@code stmt}: the calls that the statement
   * makes itself, not its implicit calls, with the subsignature of its invocation
   */
  @NonNull
  private static Set<MethodSignature> callTargetsAt(
      @NonNull CallGraph cg, @NonNull MethodSignature caller, @NonNull InvokableStmt stmt) {
    Optional<AbstractInvokeExpr> invokeExpr = stmt.getInvokeExpr();
    if (invokeExpr.isEmpty() || !cg.containsMethod(caller)) {
      return Set.of();
    }
    MethodSubSignature subSignature = invokeExpr.get().getMethodSignature().getSubSignature();
    Set<MethodSignature> targets = new HashSet<>();
    for (Call call : cg.callsFrom(caller)) {
      if (call.invokableStmt() == stmt
          && !call.isImplicit()
          && call.targetMethodSignature().getSubSignature().equals(subSignature)) {
        targets.add(call.targetMethodSignature());
      }
    }
    return targets;
  }

  /**
   * Whether this algorithm follows calls into the given method: it is concrete and the {@link
   * CallResolver} does not exclude all of its calls. An {@link ImplicitCallModel} leaves the
   * implementations of its rules' sources to such methods.
   */
  protected boolean isAnalyzed(@NonNull SootMethod method) {
    return method.isConcrete() && !callResolver.tryAdvanceMethod(method).resolvesNone();
  }

  /**
   * Returns the statement to which the edges of the given resolved statement are attributed: the
   * causing call statement for implicit invocations, otherwise the statement itself.
   */
  @NonNull
  private Call callOf(
      @NonNull MethodSignature source,
      @NonNull MethodSignature target,
      @NonNull InvokableStmt resolvedStmt) {
    InvokableStmt callSite = implicitCallSites.get(resolvedStmt);
    return callSite == null
        ? new Call(source, target, resolvedStmt)
        : new Call(
            source,
            target,
            callSite,
            (AbstractInstanceInvokeExpr) resolvedStmt.getInvokeExpr().orElseThrow());
  }

  @NonNull
  protected InvokableStmt callSiteOf(@NonNull InvokableStmt stmt) {
    return implicitCallSites.getOrDefault(stmt, stmt);
  }

  /**
   * Resolves all implicit calls caused by the given source method.
   *
   * @param sourceMethod the inspected source method
   * @param calls the statements whose calls are resolved
   * @param cg the mutable call graph where new calls will be added
   * @param frontier the work-list state in which the new target methods will be added
   */
  protected void resolveAllImplicitCallsFromSourceMethod(
      @NonNull SootMethod sourceMethod,
      @NonNull CallFilter calls,
      @NonNull MutableCallGraph cg,
      @NonNull Frontier frontier) {
    implicitCalls(sourceMethod, calls, cg, frontier);
    ArrayListMultimap<ClassType, Call> potentialStaticInitializerCalls =
        resolveAllStaticInitializerCalls(sourceMethod, calls);
    Stream<Call> staticInitializerCalls =
        postProcessingStaticInitializerCalls(potentialStaticInitializerCalls);
    addStaticInitializerCalls(staticInitializerCalls, cg, frontier);
  }

  /**
   * Resolves all potential static initializer calls caused by the given source method. This method
   * iterates over the sorted blocks of the source method, tracking whether each block contains a
   * static initializer ({@code <clinit>}) call for a specific class type. If all visited
   * predecessor blocks (meaning all statements in those blocks have been fully processed) already
   * contain a static initializer call for a given class type, the current block inherits this
   * state. Consequently, if a static initializer call is guaranteed to have occurred on all
   * incoming control flow paths, subsequent calls to the same initializer in the current block are
   * pruned to avoid creating duplicate edges.
   *
   * @param sourceMethod the inspected source method
   * @param calls the statements whose calls are resolved
   * @return a multimap containing the resolved potential static initializer calls
   */
  protected ArrayListMultimap<ClassType, Call> resolveAllStaticInitializerCalls(
      @NonNull SootMethod sourceMethod, @NonNull CallFilter calls) {
    IdentifierFactory id = view.getIdentifierFactory();
    MethodSignature sourceMethodSignature = sourceMethod.getSignature();
    MethodSubSignature sourceMethodSubSignature = sourceMethodSignature.getSubSignature();
    ArrayListMultimap<ClassType, Call> potentialClinitCalls = ArrayListMultimap.create();
    InstantiateClassValueVisitor instantiateVisitor = new InstantiateClassValueVisitor();
    // row: classType of potential static initializer call
    // column: block of the invokeStmt
    // value: true, if the classType has a static initializer call in the block
    Table<ClassType, BasicBlock<?>, Boolean> table = HashBasedTable.create();
    Set<BasicBlock<?>> visitedBlocks = new HashSet<>();
    getBody(sourceMethod)
        .getControlFlowGraph()
        .getBlocksSorted()
        .forEach(
            basicBlock -> {
              // propagate the clinit flags from predecessors BEFORE evaluating statements
              List<?> preBlocks = basicBlock.getPredecessors();
              if (!preBlocks.isEmpty()) {
                BasicBlock<?> firstPre = findFirstVisitedPredBlock(preBlocks, visitedBlocks);
                if (firstPre != null) {
                  Set<ClassType> clinitFlagsInFirstPred = new HashSet<>();
                  Map<ClassType, Boolean> firstPreClasses = table.column(firstPre);
                  for (Map.Entry<ClassType, Boolean> entry : firstPreClasses.entrySet()) {
                    if (entry.getValue()) {
                      clinitFlagsInFirstPred.add(entry.getKey());
                    }
                  }
                  for (Object preObj : preBlocks) {
                    BasicBlock<?> preBlock = (BasicBlock<?>) preObj;
                    if (!preBlock.equals(basicBlock) && visitedBlocks.contains(preBlock)) {
                      clinitFlagsInFirstPred.removeIf(
                          classType -> !Boolean.TRUE.equals(table.get(classType, preBlock)));
                    }
                  }
                  // apply inherited state to the current block
                  for (ClassType type : clinitFlagsInFirstPred) {
                    table.put(type, basicBlock, Boolean.TRUE);
                  }
                }
              }
              // iterate over stmts
              for (Stmt stmt : basicBlock.getStmts()) {
                if (!stmt.isInvokableStmt()) {
                  continue;
                }
                InvokableStmt invokableStmt = stmt.asInvokableStmt();
                // static field usage
                ClassType targetClass = null;
                if (invokableStmt.containsFieldRef()
                    && invokableStmt.getFieldRef() instanceof JStaticFieldRef) {
                  targetClass = invokableStmt.getFieldRef().getFieldSignature().getDeclClassType();
                  if (!(targetClass
                          .getFullyQualifiedName()
                          .equals(sourceMethodSignature.getDeclClassType().getFullyQualifiedName())
                      && id.isStaticInitializerSubSignature(sourceMethodSubSignature))) {
                    potentialClinitCalls.putAll(
                        findStaticInitializerCalls(
                            sourceMethod, calls, targetClass, invokableStmt, table));
                  }
                }
                // static method
                if (invokableStmt.getInvokeExpr().isPresent()) {
                  // static method call
                  AbstractInvokeExpr expr = invokableStmt.getInvokeExpr().get();
                  if (expr instanceof JStaticInvokeExpr) {
                    ClassType newTargetClass = expr.getMethodSignature().getDeclClassType();
                    // checks if the field points to the same clinit
                    if (!newTargetClass.equals(targetClass)) {
                      if (!(newTargetClass
                              .getFullyQualifiedName()
                              .equals(
                                  sourceMethodSignature.getDeclClassType().getFullyQualifiedName())
                          && id.isStaticInitializerSubSignature(sourceMethodSubSignature))) {
                        potentialClinitCalls.putAll(
                            findStaticInitializerCalls(
                                sourceMethod, calls, newTargetClass, invokableStmt, table));
                      }
                    }
                  }
                } else {
                  if (invokableStmt instanceof JAssignStmt) {
                    Value rightOp = ((JAssignStmt) invokableStmt).getRightOp();
                    // extract class type out of new, new array and new multi array
                    instantiateVisitor.init();
                    rightOp.accept(instantiateVisitor);
                    ClassType newTargetClass = instantiateVisitor.getResult();
                    // check if class type is the same as in the field which could be on the left op
                    if (newTargetClass != null && !newTargetClass.equals(targetClass)) {
                      if (!(newTargetClass
                              .getFullyQualifiedName()
                              .equals(
                                  sourceMethodSignature.getDeclClassType().getFullyQualifiedName())
                          && id.isStaticInitializerSubSignature(sourceMethodSubSignature))) {
                        potentialClinitCalls.putAll(
                            findStaticInitializerCalls(
                                sourceMethod, calls, newTargetClass, invokableStmt, table));
                      }
                    }
                  }
                }
              }
              visitedBlocks.add(basicBlock);
            });
    return potentialClinitCalls;
  }

  /**
   * Collects all potential static initializer calls of the given targetClass. An edge from the
   * sourceSig to all clinit methods of the targetClass and Superclasses will be added to the
   * MultiMap of potential static initializer calls.
   *
   * @param sourceMethod the source method causing the static initializer call
   * @param calls the statements whose calls are resolved
   * @param targetClass the class that is statically initialized
   * @param invokableStmt the statement causing the call
   * @param clinitCallTable a table tracking initialized classes per block. Rows represent class
   *     types, columns represent blocks, and a true value indicates the class has a static
   *     initializer call within or prior to that block
   * @return a multimap of newly discovered potential static initializer calls
   */
  protected ArrayListMultimap<ClassType, Call> findStaticInitializerCalls(
      SootMethod sourceMethod,
      CallFilter calls,
      ClassType targetClass,
      InvokableStmt invokableStmt,
      Table<ClassType, BasicBlock<?>, Boolean> clinitCallTable) {

    ArrayListMultimap<ClassType, Call> potentialClinitCalls = ArrayListMultimap.create();
    if (!calls.resolves(invokableStmt)) {
      return potentialClinitCalls;
    }

    ControlFlowGraph<?> cfg = getBody(sourceMethod).getControlFlowGraph();
    BasicBlock<?> currentBlock = cfg.getBlockOf(invokableStmt);
    MethodSignature sourceSig = sourceMethod.getSignature();

    // static initializer call of class + all superclasses
    Stream.concat(Stream.of(targetClass), typeHierarchy.superClassesOf(targetClass))
        .map(
            classType ->
                view.getMethod(
                    view.getIdentifierFactory().getStaticInitializerSignature(classType)))
        .filter(Optional::isPresent)
        .map(Optional::get)
        // eliminates self-calls caused by superClasses
        .filter(targetMethod -> !targetMethod.getSignature().equals(sourceSig))
        .forEach(
            targetMethod -> {
              MethodSignature targetSig = targetMethod.getSignature();
              if (virtualCallResolver.tryAdvanceCall(sourceMethod, targetSig, invokableStmt)
                  == ExplorationVerdict.STOP) {
                return;
              }
              ClassType targetClassType = targetSig.getDeclClassType();

              if (clinitCallTable.get(targetClassType, currentBlock) == null
                  || clinitCallTable.get(targetClassType, currentBlock) == Boolean.FALSE) {
                clinitCallTable.put(targetClassType, currentBlock, Boolean.TRUE);
                Call callToAdd = new Call(sourceSig, targetSig, invokableStmt);
                potentialClinitCalls.put(targetMethod.getDeclaringClassType(), callToAdd);
              }
            });
    return potentialClinitCalls;
  }

  /**
   * Returns the first visited block from a list of predecessor blocks or null if none are found.
   *
   * @param preBlocks list of all predecessor blocks
   * @param visitedBlocks set of fully processed blocks (all stmts have been iterated)
   */
  private BasicBlock<?> findFirstVisitedPredBlock(
      List<?> preBlocks, Set<BasicBlock<?>> visitedBlocks) {
    BasicBlock<?> firstPreBlock;
    for (Object preBlock : preBlocks) {
      firstPreBlock = (BasicBlock<?>) preBlock;
      if (visitedBlocks.contains(firstPreBlock)) {
        return firstPreBlock;
      }
    }
    return null;
  }

  /**
   * This method enables optional post-processing of potential static initializer call edges.
   *
   * @param potentialStaticInitializerCalls all potential static initializer calls
   * @return a stream of valid static initializer calls
   */
  protected Stream<Call> postProcessingStaticInitializerCalls(
      @NonNull ArrayListMultimap<ClassType, Call> potentialStaticInitializerCalls) {
    return potentialStaticInitializerCalls.values().stream();
  }

  /**
   * After pruning unnecessary static initializer calls from the potential candidates, this method
   * adds all remaining calls to the call graph.
   *
   * @param staticInitializerCalls stream of pruned, valid static initializer calls
   * @param cg mutable call graph where calls will be added
   * @param frontier the work-list state in which newly static initializer call targets will be
   *     added
   */
  private void addStaticInitializerCalls(
      Stream<Call> staticInitializerCalls, MutableCallGraph cg, Frontier frontier) {
    staticInitializerCalls.forEach(call -> addCallToCG(call, cg, frontier));
  }

  /**
   * This method enables optional pre-processing of a method in the call graph algorithm
   *
   * @param sourceMethod the processed method
   * @param workList the current work list that might be extended
   * @param cg the current cg that might be extended
   */
  protected abstract void preProcessingMethod(
      @NonNull MethodSignature sourceMethod,
      @NonNull Deque<MethodSignature> workList,
      @NonNull MutableCallGraph cg);

  /**
   * This method enables optional post-processing of a method in the call graph algorithm
   *
   * @param sourceMethod the processed method
   * @param workList the current work list that might be extended
   * @param cg the current cg that might be extended
   */
  protected abstract void postProcessingMethod(
      @NonNull MethodSignature sourceMethod,
      @NonNull Deque<MethodSignature> workList,
      @NonNull MutableCallGraph cg);

  @NonNull
  @Override
  public CallGraph addClass(@NonNull CallGraph oldCallGraph, @NonNull ClassType classType) {
    SootClass clazz = view.getClassOrThrow(classType);
    Set<MethodSignature> newMethodSignatures =
        clazz.getMethods().stream()
            .map(Method::getSignature)
            .filter(methodSig -> !oldCallGraph.containsMethod(methodSig))
            .collect(Collectors.toSet());

    // were all the added method signatures already visited in the CallGraph? i.e. is there
    // something to add?
    if (newMethodSignatures.isEmpty()) {
      return oldCallGraph;
    }

    MutableCallGraph updated = oldCallGraph.copy();

    // Step 1: Add edges from the new methods to other methods
    Deque<MethodSignature> workList = new ArrayDeque<>(newMethodSignatures);
    Set<MethodSignature> processed = new HashSet<>(oldCallGraph.getMethodSignatures());
    processWorkList(new Frontier(workList, processed), updated);

    // Step 2: Add edges from old methods to methods overridden in the new class
    Stream<ClassType> superClasses = typeHierarchy.superClassesOf(classType);
    Stream<ClassType> implementedInterfaces = typeHierarchy.implementedInterfacesOf(classType);
    Stream<ClassType> superTypes = Stream.concat(superClasses, implementedInterfaces);

    Set<MethodSubSignature> newMethodSubSigs =
        newMethodSignatures.stream()
            .map(MethodSignature::getSubSignature)
            .collect(Collectors.toSet());

    superTypes
        .map(view::getClass)
        .filter(Optional::isPresent)
        .map(Optional::get)
        .flatMap(superType -> superType.getMethods().stream())
        .map(Method::getSignature)
        .filter(
            superTypeMethodSig -> newMethodSubSigs.contains(superTypeMethodSig.getSubSignature()))
        .forEach(
            overriddenMethodSig -> {
              //noinspection OptionalGetWithoutIsPresent (We know this exists)
              MethodSignature overridingMethodSig =
                  clazz.getMethod(overriddenMethodSig.getSubSignature()).get().getSignature();

              if (updated.containsMethod(overriddenMethodSig)) {
                for (Call calls : updated.callsTo(overriddenMethodSig)) {
                  updated.addCall(
                      new Call(
                          calls.sourceMethodSignature(),
                          overridingMethodSig,
                          calls.invokableStmt(),
                          calls.implicitInvocation()));
                }
              }
            });

    return updated;
  }

  /**
   * The method iterates over all classes present in view, and finds method with name main and
   * SourceType - Application. This method is used by initialize() method used for creating call
   * graph and the call graph is created by considering the main method as an entry point.
   *
   * <p>The method throws an exception if there is no main method in any of the classes or if there
   * are more than one main method.
   *
   * @return - MethodSignature of main method.
   */
  public MethodSignature findMainMethod() {
    Collection<SootMethod> mainMethods =
        view.getClasses()
            .filter(aClass -> !aClass.isLibraryClass())
            .flatMap(aClass -> aClass.getMethods().stream())
            .filter(method -> method.isStatic() && method.isMain(view.getIdentifierFactory()))
            .collect(Collectors.toSet());

    if (mainMethods.size() > 1) {
      throw new RuntimeException(
          "There are more than 1 main method present.\n Below main methods are found: \n"
              + mainMethods
              + "\n initialize() method can be used if only one main method exists. \n You can specify these main methods as entry points by passing them as parameter to initialize method.");
    } else if (mainMethods.isEmpty()) {
      throw new RuntimeException(
          "No main method is present in the input programs. initialize() method can be used if only one main method exists in the input program and that should be used as entry point for call graph. \n Please specify entry point as a parameter to initialize method.");
    }

    return mainMethods.stream().findFirst().get().getSignature();
  }

  /**
   * This method resolves the possible targets of a given invoke expression. The results are
   * dependable of the applied call graph algorithm. therefore, it is abstract.
   *
   * @param method the method object that contains the given invoke expression in the body.
   * @param invokableStmt it contains the call which is resolved.
   * @return a stream of all reachable method signatures defined by the applied call graph
   *     algorithm.
   */
  @NonNull
  protected abstract Stream<MethodSignature> resolveCall(
      SootMethod method, InvokableStmt invokableStmt);

  /**
   * Resolves the targets of an invokedynamic expression via the configured {@link
   * DynamicInvokeResolver} (by default: the methods referenced by its bootstrap method handles,
   * e.g. the synthetic lambda body passed to {@code LambdaMetafactory}). These methods are treated
   * as call targets of the invokedynamic statement, so that code reached only via lambdas becomes
   * part of the call graph.
   *
   * @param dynamicInvokeExpr the invokedynamic expression
   * @return the (concretely dispatched) signatures of the resolved targets
   */
  @NonNull
  protected Stream<MethodSignature> resolveDynamicInvokeTargets(
      @NonNull JDynamicInvokeExpr dynamicInvokeExpr) {
    return dynamicInvokeResolver.creationSiteTargets(dynamicInvokeExpr).stream()
        .map(DynamicInvokeTarget::method)
        .map(sig -> resolveConcreteDispatch(view, sig).orElse(sig));
  }

  /**
   * Searches for the signature of the method that is the concrete implementation of <code>m</code>.
   * This is done by checking each superclass and the class itself for whether it contains the
   * concrete implementation.
   *
   * @param view the view providing access to all classes
   * @param m the method signature to resolve
   * @return the concrete implementing method signature, or empty if not found or abstract
   */
  @NonNull
  public static Optional<MethodSignature> resolveConcreteDispatch(View view, MethodSignature m) {
    Optional<? extends SootMethod> methodOp = findConcreteMethod(view, m);
    if (methodOp.isPresent()) {
      SootMethod method = methodOp.get();
      if (method.isAbstract()) {
        return Optional.empty();
      }
      return Optional.of(method.getSignature());
    }
    return Optional.empty();
  }

  /**
   * searches the method object in the given hierarchy
   *
   * @param view it contains all classes
   * @param sig the signature of the searched method
   * @return the found method object, or null if the method was not found.
   */
  protected static Optional<? extends SootMethod> findConcreteMethod(
      @NonNull View view, @NonNull MethodSignature sig) {
    return MethodLookup.lookup(view, sig.getDeclClassType(), sig.getSubSignature());
  }

  /** Returns true if the given class type represents an interface. */
  protected boolean isInterface(ClassType classType) {
    return typeHierarchy.isInterface(classType);
  }
}
