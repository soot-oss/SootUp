package sootup.analysis.interprocedural.icfg;

/*-
 * #%L
 * Soot - a J*va Optimization Framework
 * %%
 * Copyright (C) 2022 Kadiray Karakaya and others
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

import com.google.common.cache.CacheLoader;
import com.google.common.cache.LoadingCache;
import heros.DontSynchronize;
import heros.InterproceduralCFG;
import heros.SynchronizedBy;
import heros.ThreadSafe;
import heros.solver.IDESolver;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import org.jspecify.annotations.NonNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import sootup.callgraph.CallGraph;
import sootup.callgraph.CallGraph.Call;
import sootup.callgraph.ClassHierarchyAnalysisAlgorithm;
import sootup.core.graph.ControlFlowGraph;
import sootup.core.jimple.common.stmt.Stmt;
import sootup.core.model.Body;
import sootup.core.model.SootMethod;
import sootup.core.signatures.MethodSignature;
import sootup.core.views.View;

/**
 * Default implementation for the {@link InterproceduralCFG} interface. Includes all statements
 * reachable from entrypoints through explicit call statements or through calls to {@link
 * Thread#start()}.
 *
 * <p>This class is designed to be thread safe, and subclasses of this class must be designed in a
 * thread-safe way, too.
 */
@ThreadSafe
public class JimpleBasedInterproceduralCFG extends AbstractJimpleBasedICFG {

  protected static final Logger logger =
      LoggerFactory.getLogger(JimpleBasedInterproceduralCFG.class);

  /**
   * Kept for API compatibility with Soot. SootUp call graphs do not distinguish reflective call
   * edges, so this flag currently has no effect: all edges of the call graph are used.
   */
  protected boolean includeReflectiveCalls;

  /**
   * Whether call targets without a body (e.g. native methods) are callees of their call sites, like
   * Soot's includePhantomCallees. No flow enters such a callee, but a client learns the target of
   * the call, e.g. to apply its own model of the method.
   */
  protected volatile boolean includeBodylessCallees = false;

  @DontSynchronize("readonly")
  protected final CallGraph cg;

  /** Decides whether the statements of a method are registered when the ICFG is created. */
  private final Predicate<SootMethod> registerEagerly;

  /** The methods of the call graph whose statements are not registered yet. */
  private final Set<MethodSignature> lazyMethods = ConcurrentHashMap.newKeySet();

  protected CacheLoader<Stmt, Collection<SootMethod>> loaderUnitToCallees =
      new CacheLoader<>() {
        @NonNull
        @Override
        public Collection<SootMethod> load(Stmt stmt) {
          if (!isCallStmt(stmt)) {
            return Collections.emptyList();
          }
          Body body = findBodyOf(stmt);
          if (body == null) {
            return Collections.emptyList();
          }
          MethodSignature callerSignature = body.getMethodSignature();
          if (!cg.containsMethod(callerSignature)) {
            logger.debug("Method {} is not reachable in the Call Graph", callerSignature);
            return Collections.emptyList();
          }
          // the call graph determines the possible targets of the call site, e.g. all overriding
          // implementations of a virtual call
          ArrayList<SootMethod> res = new ArrayList<>();
          for (CallGraph.Call call : cg.callsFrom(callerSignature)) {
            if (call.invokableStmt() != stmt) {
              continue;
            }
            Optional<? extends SootMethod> smOpt = view.getMethod(call.targetMethodSignature());
            if (smOpt.isPresent() && (includeBodylessCallees || smOpt.get().hasBody())) {
              res.add(smOpt.get());
            } else {
              logger.debug(
                  "Call target {} has no body and is not included", call.targetMethodSignature());
            }
          }
          res.trimToSize();
          return res;
        }
      };

  @SynchronizedBy("by use of synchronized LoadingCache class")
  protected final LoadingCache<Stmt, Collection<SootMethod>> stmtToCallees =
      IDESolver.DEFAULT_CACHE_BUILDER.build(loaderUnitToCallees);

  protected CacheLoader<SootMethod, Collection<Stmt>> loaderMethodToCallers =
      new CacheLoader<>() {
        @NonNull
        @Override
        public Collection<Stmt> load(SootMethod method) {
          Set<CallGraph.Call> calls = cg.callsTo(method.getSignature());
          // the call statements are handed out, so their methods must be known as their owners
          for (CallGraph.Call call : calls) {
            view.getMethod(call.sourceMethodSignature())
                .ifPresent(JimpleBasedInterproceduralCFG.this::registerOwnersOf);
          }
          return calls.stream().map(Call::invokableStmt).collect(Collectors.toSet());
        }
      };

  @SynchronizedBy("by use of synchronized LoadingCache class")
  protected final LoadingCache<SootMethod, Collection<Stmt>> methodToCallers =
      IDESolver.DEFAULT_CACHE_BUILDER.build(loaderMethodToCallers);

  public JimpleBasedInterproceduralCFG(
      View view,
      List<MethodSignature> cgEntryPoints,
      boolean enableExceptions,
      boolean includeReflectiveCalls) {
    this(
        new ClassHierarchyAnalysisAlgorithm(view).initialize(cgEntryPoints),
        view,
        enableExceptions,
        includeReflectiveCalls);
  }

  public JimpleBasedInterproceduralCFG(
      CallGraph cg, View view, boolean enableExceptions, boolean includeReflectiveCalls) {
    this(cg, view, enableExceptions, includeReflectiveCalls, method -> true);
  }

  /**
   * Creates an ICFG that registers the statements of only some methods of the call graph upfront.
   * The statements of the other methods are registered when a client first asks for the start
   * points, end points, calls or control flow graph of the method, or for a statement that is not
   * known yet. Methods whose bodies no client uses are then not loaded, e.g., library methods whose
   * calls the call graph did not resolve.
   *
   * @param registerEagerly decides for each method of the call graph whether its statements are
   *     registered when the ICFG is created
   */
  public JimpleBasedInterproceduralCFG(
      CallGraph cg,
      View view,
      boolean enableExceptions,
      boolean includeReflectiveCalls,
      Predicate<SootMethod> registerEagerly) {
    super(enableExceptions);
    this.includeReflectiveCalls = includeReflectiveCalls;
    this.view = view;
    this.cg = cg;
    this.registerEagerly = registerEagerly;
    initializeStmtToOwner();
  }

  /**
   * Sets whether call targets without a body (e.g. native methods) are reported as callees of their
   * call sites. By default, only targets with a body are callees. Changing it drops the callees
   * computed so far.
   *
   * @param includeBodylessCallees whether callees without a body are included
   */
  public void setIncludeBodylessCallees(boolean includeBodylessCallees) {
    this.includeBodylessCallees = includeBodylessCallees;
    stmtToCallees.invalidateAll();
  }

  public CallGraph getCg() {
    return cg;
  }

  public String buildICFGGraph(CallGraph callGraph) {
    Map<MethodSignature, ControlFlowGraph<?>> signatureToControlFlowGraph = new LinkedHashMap<>();
    computeAllCalls(callGraph.getEntryMethods(), signatureToControlFlowGraph, callGraph);
    return ICFGDotExporter.buildICFGGraph(signatureToControlFlowGraph, view, callGraph);
  }

  public void computeAllCalls(
      List<MethodSignature> entryPoints,
      Map<MethodSignature, ControlFlowGraph<?>> signatureToControlFlowGraph,
      CallGraph callGraph) {
    ArrayList<MethodSignature> visitedMethods = new ArrayList<>();
    computeAllCalls(entryPoints, signatureToControlFlowGraph, callGraph, visitedMethods);
  }

  private void computeAllCalls(
      List<MethodSignature> entryPoints,
      Map<MethodSignature, ControlFlowGraph<?>> signatureToControlFlowGraph,
      CallGraph callGraph,
      List<MethodSignature> visitedMethods) {
    visitedMethods.addAll(entryPoints);
    for (MethodSignature methodSignature : entryPoints) {
      final Optional<? extends SootMethod> methodOpt = view.getMethod(methodSignature);
      // return if the methodSignature is already added to the hashMap to avoid stackoverflow error.
      if (signatureToControlFlowGraph.containsKey(methodSignature)) {
        return;
      }
      if (methodOpt.isPresent()) {
        SootMethod sootMethod = methodOpt.get();
        if (sootMethod.hasBody()) {
          ControlFlowGraph<?> controlFlowGraph = sootMethod.getBody().getControlFlowGraph();
          signatureToControlFlowGraph.put(methodSignature, controlFlowGraph);
        }
      }
      callGraph.callTargetsFrom(methodSignature).stream()
          .filter(methodSignature1 -> !visitedMethods.contains(methodSignature1))
          .forEach(
              nextMethodSignature ->
                  computeAllCalls(
                      Collections.singletonList(nextMethodSignature),
                      signatureToControlFlowGraph,
                      callGraph,
                      visitedMethods));
    }
  }

  protected void initializeStmtToOwner() {
    for (MethodSignature methodSignature : cg.getMethodSignatures()) {
      final Optional<? extends SootMethod> methodOpt = view.getMethod(methodSignature);
      methodOpt.ifPresent(
          method -> {
            if (registerEagerly.test(method)) {
              initializeStmtToOwner(method);
            } else {
              lazyMethods.add(methodSignature);
            }
          });
    }
  }

  @Override
  protected void registerOwnersOf(SootMethod m) {
    if (!lazyMethods.contains(m.getSignature())) {
      return;
    }
    // a method leaves the set only after its statements are registered
    synchronized (lazyMethods) {
      if (lazyMethods.contains(m.getSignature())) {
        initializeStmtToOwner(m);
        lazyMethods.remove(m.getSignature());
      }
    }
  }

  @Override
  protected void registerRemainingOwners() {
    if (lazyMethods.isEmpty()) {
      return;
    }
    synchronized (lazyMethods) {
      for (MethodSignature methodSignature : new ArrayList<>(lazyMethods)) {
        view.getMethod(methodSignature).ifPresent(this::initializeStmtToOwner);
        lazyMethods.remove(methodSignature);
      }
    }
  }

  @Override
  protected Collection<MethodSignature> getCallTargets(MethodSignature caller, Stmt call) {
    if (!cg.containsMethod(caller)) {
      return Collections.emptyList();
    }
    List<MethodSignature> targets = new ArrayList<>();
    for (CallGraph.Call c : cg.callsFrom(caller)) {
      if (c.invokableStmt() == call) {
        targets.add(c.targetMethodSignature());
      }
    }
    return targets;
  }

  @Override
  public Collection<SootMethod> getCalleesOfCallAt(@NonNull Stmt u) {
    return stmtToCallees.getUnchecked(u);
  }

  @Override
  public Collection<Stmt> getCallersOf(@NonNull SootMethod m) {
    return methodToCallers.getUnchecked(m);
  }
}
