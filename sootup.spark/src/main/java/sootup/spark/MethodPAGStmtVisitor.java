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
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.experimental.FieldDefaults;
import lombok.experimental.NonFinal;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import sootup.callgraph.AbstractCallGraphAlgorithm;
import sootup.callgraph.CallGraph;
import sootup.callgraph.MethodLookup;
import sootup.callgraph.invokedynamic.DynamicInvokeResolver;
import sootup.callgraph.invokedynamic.DynamicInvokeTarget;
import sootup.callgraph.invokedynamic.FunctionalObject;
import sootup.callgraph.reflection.ReflectionModel;
import sootup.core.jimple.basic.EquivKey;
import sootup.core.jimple.common.Immediate;
import sootup.core.jimple.common.Local;
import sootup.core.jimple.common.Value;
import sootup.core.jimple.common.expr.AbstractInstanceInvokeExpr;
import sootup.core.jimple.common.expr.AbstractInvokeExpr;
import sootup.core.jimple.common.expr.JDynamicInvokeExpr;
import sootup.core.jimple.common.expr.JNewMultiArrayExpr;
import sootup.core.jimple.common.expr.JSpecialInvokeExpr;
import sootup.core.jimple.common.expr.JStaticInvokeExpr;
import sootup.core.jimple.common.ref.JCaughtExceptionRef;
import sootup.core.jimple.common.stmt.InvokableStmt;
import sootup.core.jimple.common.stmt.JAssignStmt;
import sootup.core.jimple.common.stmt.JIdentityStmt;
import sootup.core.jimple.common.stmt.JInvokeStmt;
import sootup.core.jimple.common.stmt.JThrowStmt;
import sootup.core.jimple.common.stmt.Stmt;
import sootup.core.jimple.visitor.AbstractStmtVisitor;
import sootup.core.model.Body;
import sootup.core.model.SootMethod;
import sootup.core.signatures.MethodSignature;
import sootup.core.types.PrimitiveType;
import sootup.core.views.View;
import sootup.spark.MethodBoundaryNodes.Boundary;
import sootup.spark.node.AllocationNode;
import sootup.spark.node.LambdaAllocationNode;
import sootup.spark.node.Node;
import sootup.spark.node.ValueToNodeConversionVisitor;

@Slf4j
@Builder
@Getter
@FieldDefaults(makeFinal = true, level = AccessLevel.PRIVATE)
public class MethodPAGStmtVisitor extends AbstractStmtVisitor {

  MethodSignature methodSignature;
  CallGraph callGraph;
  View view;
  NodeFactory nodeFactory;

  /** Must be the model the call graph was built with, so callee bodies match its edges. */
  @Builder.Default ReflectionModel reflectionModel = ReflectionModel.none();

  /** Must be the resolver the call graph was built with, so invokedynamic edges match. */
  @Builder.Default
  DynamicInvokeResolver dynamicInvokeResolver = DynamicInvokeResolver.bootstrapMethodHandles();

  /**
   * CHA mode: the functional objects of the call graph's methods, by {@link
   * FunctionalObject#dispatchedImplementation}. A call edge to such a method from an interface call
   * the object {@link FunctionalObject#answers answers} is a lambda call.
   */
  @Builder.Default Map<MethodSignature, List<FunctionalObject>> functionalObjects = Map.of();

  /** The points-to analysis that gets the edges, and adds them to its PAG */
  @Getter(AccessLevel.NONE)
  @NonNull IncrementalPointsToAnalysis pointsTo;

  /** The interfaces of the called methods, or null to compute them for this visitor only */
  @Getter(AccessLevel.NONE)
  @NonFinal
  @Nullable MethodBoundaryNodes boundaryNodes;

  /** CHA mode: the statements of the method, or null if they are not known */
  @Getter(AccessLevel.NONE)
  @Nullable Collection<Stmt> stmts;

  /** CHA mode: the explicit calls of the method by their statement, see {@link #callsAt} */
  @Getter(AccessLevel.NONE)
  Map<InvokableStmt, List<CallGraph.Call>> callsByStmt = new HashMap<>();

  /**
   * CHA mode: the explicit calls whose statement is not one of the method's, by an equivalent
   * statement of the method, see {@link #callsAt}
   */
  @Getter(AccessLevel.NONE)
  Map<EquivKey<Stmt>, List<CallGraph.Call>> callsByEquivalentStmt = new HashMap<>();

  /**
   * CHA mode: the explicit calls whose statement is not one of the method's and is equivalent to
   * none of them, see {@link #callsAt}
   */
  @Getter(AccessLevel.NONE)
  List<CallGraph.Call> unmatchedCalls = new ArrayList<>();

  /** CHA mode: whether the calls have been sorted into the three collections above */
  @Getter(AccessLevel.NONE)
  @NonFinal
  boolean callsSorted;

  /** Captured invoke site whose targets are decided by the OTF builder via points-to. */
  public record PendingVirtualCall(
      MethodSignature srcSig, AbstractInvokeExpr expr, Optional<Value> lhs, InvokableStmt stmt) {}

  /**
   * Optional state activated only when the OTF call graph builder runs. When non-null, virtual
   * invocations are recorded via {@link #otfPendingVirtualCalls} instead of being resolved against
   * the (still-empty) call graph; static and special invocations are still resolved at visit time
   * since their targets are determined by the static type of the call.
   */
  OtfContext otfContext;

  /** Bag of OTF-only collaborators; null in CHA mode. */
  public record OtfContext(
      OnTheFlyCallGraph callGraph,
      List<PendingVirtualCall> otfPendingVirtualCalls,
      MethodLookup methodLookup) {}

  @Override
  public void caseAssignStmt(JAssignStmt stmt) {
    if (stmt.isInvokableStmt() && stmt.asInvokableStmt().getInvokeExpr().isPresent()) {
      FunctionalObject.of(stmt, dynamicInvokeResolver, view)
          .ifPresent(
              fo ->
                  nodeFactory
                      .createNode(stmt.getLeftOp(), methodSignature)
                      .ifPresent(lhsNode -> addPagEdge(lambdaAllocation(fo), lhsNode)));
      handleInvokeExpr(
          stmt.asInvokableStmt().getInvokeExpr().get(),
          Optional.of(stmt.getLeftOp()),
          stmt.asInvokableStmt());
    } else { // regular assignment
      val left = stmt.getLeftOp();
      val right = stmt.getRightOp();
      if (left.getType() instanceof PrimitiveType) {
        return; // holds no objects
      }
      val leftNode = nodeFactory.createNode(left, methodSignature);
      val rightNode = nodeFactory.createNode(right, methodSignature);
      if (leftNode.isPresent() && rightNode.isPresent()) {
        addPagEdge(rightNode.get(), leftNode.get());
        if (right instanceof JNewMultiArrayExpr multiArray && left instanceof Local target) {
          nodeFactory
              .createInnerArrayEdges(multiArray, target, methodSignature)
              .forEach(edge -> addPagEdge(edge.getKey(), edge.getValue()));
        }
      } else {
        // e.g. an assignment of null
        log.debug("Missing nodes for left: {} <- right: {}", left, right);
      }
    }
  }

  /**
   * At each call site, assignment edges are added from the nodes representing the actual arguments
   * to the nodes representing the corresponding parameters of all methods that may be targets of
   * the call site, and an assignment edge is added from the return node of each of these methods to
   * the node for the variable that receives the return value (if any) at the call site.
   */
  @Override
  public void caseInvokeStmt(JInvokeStmt stmt) {
    handleInvokeExpr(
        stmt.asInvokableStmt().getInvokeExpr().get(), Optional.empty(), stmt.asInvokableStmt());
  }

  /** {@code e := @caughtexception}: the handler receives the thrown exceptions. */
  @Override
  public void caseIdentityStmt(JIdentityStmt stmt) {
    if (stmt.getRightOp() instanceof JCaughtExceptionRef) {
      val left = nodeFactory.createNode(stmt.getLeftOp(), methodSignature);
      val thrown = nodeFactory.createNode(stmt.getRightOp(), methodSignature);
      if (left.isPresent() && thrown.isPresent()) {
        addPagEdge(thrown.get(), left.get());
      }
    }
  }

  /** {@code throw e}: the exception may reach any handler. */
  @Override
  public void caseThrowStmt(JThrowStmt stmt) {
    val thrown = nodeFactory.createNode(stmt.getOp(), methodSignature);
    if (thrown.isPresent()) {
      addPagEdge(
          thrown.get(), ValueToNodeConversionVisitor.thrownExceptions(view.getIdentifierFactory()));
    }
  }

  /** Adds an edge to the PAG through the points-to analysis */
  private void addPagEdge(Node source, Node target) {
    pointsTo.addEdge(source, target);
  }

  /**
   * The builder inserts edges into the pointer assignment graph to represent pointer flow through
   * method parameters and return values. In CHA mode, targets are taken from the pre-built call
   * graph. In OTF mode, static and special invokes are resolved here directly (their targets are
   * fixed by the static call type), while virtual / interface invokes are recorded as pending so
   * the OTF driver can resolve them once points-to information for the receiver is known.
   */
  private void handleInvokeExpr(AbstractInvokeExpr expr, Optional<Value> lhs, InvokableStmt stmt) {
    if (otfContext != null) {
      handleInvokeExprOtf(expr, lhs, stmt);
      return;
    }
    if (expr instanceof JDynamicInvokeExpr dynamicInvokeExpr) {
      for (DynamicInvokeTarget target : dynamicInvokeResolver.resolve(dynamicInvokeExpr)) {
        MethodSignature targetSig = dispatch(target);
        // a lambda body is called elsewhere (or at the creation site, if so configured)
        if (target.lambdaImplementation()
            ? callGraph.containsMethod(targetSig)
            : callGraph.containsCall(methodSignature, targetSig, stmt)) {
          installCaptureEdges(dynamicInvokeExpr, target, targetSig);
        }
      }
      return;
    }
    Set<MethodSignature> lambdaTargets = new HashSet<>();
    if (expr instanceof AbstractInstanceInvokeExpr instanceExpr) {
      for (CallGraph.Call call : callsAt(stmt)) {
        MethodSignature targetSig = call.targetMethodSignature();
        for (FunctionalObject fo : functionalObjects.getOrDefault(targetSig, List.of())) {
          if (fo.answers(expr.getMethodSignature(), view.getTypeHierarchy())) {
            installLambdaCallEdges(instanceExpr, lhs, stmt, fo, targetSig);
            lambdaTargets.add(targetSig);
          }
        }
      }
    }
    callsAt(stmt).stream()
        .map(CallGraph.Call::targetMethodSignature)
        .distinct()
        .filter(targetMethodSig -> !lambdaTargets.contains(targetMethodSig))
        .filter(
            targetMethodSig ->
                targetMethodSig
                    .getSubSignature()
                    .equals(expr.getMethodSignature().getSubSignature()))
        .forEach(targetMethodSig -> installCallEdges(expr, lhs, targetMethodSig));
    // implicit calls of the statement: their invocation gives receiver and arguments
    for (CallGraph.Call call : callGraph.callsFrom(methodSignature)) {
      if (call.isImplicit() && call.invokableStmt() == stmt) {
        installCallEdges(call.implicitInvocation(), Optional.empty(), call.targetMethodSignature());
      }
    }
  }

  /**
   * The explicit calls at the statement. A call graph that the client supplied may have been built
   * on other instances of the statements, e.g. on another view, or on the body before reflective
   * calls were made explicit. Such a call belongs to the statements that are equivalent to its own,
   * as SootUp's call graph algorithms give equivalent statements the same targets. A call whose
   * statement is equivalent to none belongs to every statement, which is sound but imprecise; this
   * is logged. If the statements of the method are not known, calls are matched by identity only.
   */
  private List<CallGraph.Call> callsAt(InvokableStmt stmt) {
    if (!callsSorted) {
      sortCalls();
    }
    List<CallGraph.Call> calls = new ArrayList<>(callsByStmt.getOrDefault(stmt, List.of()));
    calls.addAll(callsByEquivalentStmt.getOrDefault(new EquivKey<>(stmt), List.of()));
    calls.addAll(unmatchedCalls);
    return calls;
  }

  /** Sorts the explicit calls of the method by their statements, see {@link #callsAt} */
  private void sortCalls() {
    callsSorted = true;
    Set<Stmt> known = stmts == null ? null : Collections.newSetFromMap(new IdentityHashMap<>());
    Set<EquivKey<Stmt>> equivalents = stmts == null ? null : new HashSet<>();
    if (stmts != null) {
      for (Stmt s : stmts) {
        known.add(s);
        equivalents.add(new EquivKey<>(s));
      }
    }
    for (CallGraph.Call call : callGraph.callsFrom(methodSignature)) {
      if (call.isImplicit()) {
        continue;
      }
      InvokableStmt callStmt = call.invokableStmt();
      if (known == null || known.contains(callStmt)) {
        callsByStmt.computeIfAbsent(callStmt, k -> new ArrayList<>()).add(call);
      } else if (equivalents.contains(new EquivKey<Stmt>(callStmt))) {
        callsByEquivalentStmt
            .computeIfAbsent(new EquivKey<>(callStmt), k -> new ArrayList<>())
            .add(call);
      } else {
        unmatchedCalls.add(call);
      }
    }
    if (!unmatchedCalls.isEmpty()) {
      log.warn(
          "{} call(s) of the call graph from {} have statements that are not in its body, e.g. {};"
              + " they are bound at every call in the method",
          unmatchedCalls.size(),
          methodSignature,
          unmatchedCalls.get(0).invokableStmt());
    }
  }

  private void handleInvokeExprOtf(
      AbstractInvokeExpr expr, Optional<Value> lhs, InvokableStmt stmt) {
    if (!otfContext.callGraph().resolves(methodSignature, stmt)) {
      // the CallResolver excludes the calls of the statement
      return;
    }
    if (expr instanceof JStaticInvokeExpr || expr instanceof JSpecialInvokeExpr) {
      // The reference can name a subclass of the declaring class, e.g. Sub.staticMethod() or
      // super.inherited(). Resolving it is enough: there is no receiver to select on, and a super
      // call's selection starts at the referenced direct superclass, which resolution already does.
      MethodSignature targetSig =
          otfContext
              .methodLookup()
              .find(expr.getMethodSignature())
              .map(SootMethod::getSignature)
              .orElse(expr.getMethodSignature());
      // Record direct call edge in the OTF call graph and enqueue the target.
      if (addOtfCallEdge(targetSig, stmt)) {
        installCallEdges(expr, lhs, targetSig);
      }
      return;
    }
    if (expr instanceof JDynamicInvokeExpr dynamicInvokeExpr) {
      // invokedynamic call sites have no dispatch receiver to defer resolution on, so they must
      // not be queued as a PendingVirtualCall (Solver.solveOnTheFly casts every pending call's
      // expr to AbstractInstanceInvokeExpr). Their targets are fixed by the bootstrap arguments,
      // resolved exactly as CHA mode does. Lambda bodies are called where the object is called
      // (Solver.solveOnTheFly), captures still bind here.
      for (DynamicInvokeTarget target : dynamicInvokeResolver.resolve(dynamicInvokeExpr)) {
        installCaptureEdges(dynamicInvokeExpr, target, dispatch(target));
      }
      for (DynamicInvokeTarget target :
          dynamicInvokeResolver.creationSiteTargets(dynamicInvokeExpr)) {
        addOtfCallEdge(dispatch(target), stmt);
      }
      return;
    }
    // Virtual or interface invoke: defer until the receiver's points-to set is known.
    otfContext
        .otfPendingVirtualCalls()
        .add(new PendingVirtualCall(methodSignature, expr, lhs, stmt));
  }

  /** Adds the call to the OTF call graph; returns whether it is in the call graph */
  private boolean addOtfCallEdge(MethodSignature targetSig, InvokableStmt stmt) {
    return otfContext.callGraph().addCall(new CallGraph.Call(methodSignature, targetSig, stmt));
  }

  /**
   * Installs the receiver/parameter/return PAG edges connecting one call site to one resolved
   * target method. Public so the OTF driver can invoke it after virtual dispatch resolves a new
   * target on a previously-deferred call site.
   */
  public void installCallEdges(
      AbstractInvokeExpr expr, Optional<Value> lhs, MethodSignature targetMethodSig) {
    boundary(targetMethodSig)
        .ifPresent(
            target -> {
              if (expr instanceof AbstractInstanceInvokeExpr instanceExpr
                  && target.thisNode() != null) {
                nodeFactory
                    .createNode(instanceExpr.getBase(), methodSignature)
                    .ifPresent(base -> addPagEdge(base, target.thisNode()));
              }
              installArgumentAndResultEdges(expr, lhs, target);
            });
  }

  /**
   * Like {@link #installCallEdges}, but for a virtual call in OTF mode: of the objects that the
   * receiver points to, only those flow to {@code this} that run the target. The caller passes them
   * on, as it knows what each object dispatches to.
   */
  void installVirtualCallEdges(
      AbstractInstanceInvokeExpr expr, Optional<Value> lhs, Boundary target) {
    if (target.thisNode() != null) {
      nodeFactory
          .createNode(expr.getBase(), methodSignature)
          .ifPresent(base -> pointsTo.addReceiverEdge(base, target.thisNode()));
    }
    installArgumentAndResultEdges(expr, lhs, target);
  }

  private void installArgumentAndResultEdges(
      AbstractInvokeExpr expr, Optional<Value> lhs, Boundary target) {
    for (int i = 0; i < expr.getArgCount(); i++) {
      installArgumentEdge(expr.getArg(i), target.parameter(i));
    }
    installResultEdges(lhs, target);
  }

  private void installArgumentEdge(Immediate argument, @Nullable Node parameter) {
    if (parameter != null) {
      nodeFactory
          .createNode(argument, methodSignature)
          .ifPresent(argumentNode -> addPagEdge(argumentNode, parameter));
    }
  }

  private void installResultEdges(Optional<Value> lhs, Boundary target) {
    if (!target.returnValues().isEmpty()) {
      lhs.flatMap(l -> nodeFactory.createNode(l, methodSignature))
          .ifPresent(
              lhsNode -> target.returnValues().forEach(returned -> addPagEdge(returned, lhsNode)));
    }
  }

  /**
   * Installs the PAG edges of a call that reaches the body of {@code fo} ({@code targetMethodSig}):
   * the call's arguments go to the parameters / receiver {@link FunctionalObject#samArgumentIndex}
   * names; the result flows to {@code lhs}: the body's return value or, for a constructor
   * reference, a fresh object (also bound to the constructor's receiver). Captured values are bound
   * at the creation site ({@link #installCaptureEdges}).
   */
  public void installLambdaCallEdges(
      AbstractInstanceInvokeExpr expr,
      Optional<Value> lhs,
      InvokableStmt stmt,
      FunctionalObject fo,
      MethodSignature targetMethodSig) {
    Boundary target = boundary(targetMethodSig).orElse(null);
    if (target == null) return;
    for (int j = 0; j < expr.getArgCount(); j++) {
      installArgumentEdge(expr.getArg(j), parameterNode(target, fo.samArgumentIndex(j)));
    }
    if (fo.isConstructorReference()) {
      AllocationNode created =
          AllocationNode.builder()
              .type(targetMethodSig.getDeclClassType())
              .containingMethodSig(methodSignature)
              .allocationSite(stmt)
              .build();
      lhs.flatMap(l -> nodeFactory.createNode(l, methodSignature))
          .ifPresent(node -> addPagEdge(created, node));
      if (target.thisNode() != null) {
        addPagEdge(created, target.thisNode());
      }
      return;
    }
    installResultEdges(lhs, target);
  }

  /**
   * The object {@code fo} creates, one per creation site. Its site is its identity, which {@code
   * typesForSites} must not drop: all lambdas of an interface have the same type.
   */
  private LambdaAllocationNode lambdaAllocation(FunctionalObject fo) {
    return LambdaAllocationNode.builder()
        .type(fo.functionalInterface())
        .containingMethodSig(methodSignature)
        .allocationSite(fo)
        .functionalObject(fo)
        .build();
  }

  /** The concrete implementation of {@code target}, matching CHA's invokedynamic edges. */
  private MethodSignature dispatch(DynamicInvokeTarget target) {
    return AbstractCallGraphAlgorithm.resolveConcreteDispatch(view, target.method())
        .orElse(target.method());
  }

  /**
   * Binds the values an invokedynamic call site captures to the receiver/parameters of its target
   * (see {@link DynamicInvokeTarget#captureParameterIndex(int)}). No return edge: the call site
   * yields the functional object, not the target's result.
   */
  private void installCaptureEdges(
      JDynamicInvokeExpr expr, DynamicInvokeTarget target, MethodSignature targetMethodSig) {
    Boundary targetBoundary = boundary(targetMethodSig).orElse(null);
    if (targetBoundary == null) return;
    for (int i = 0; i < expr.getArgCount(); i++) {
      installArgumentEdge(
          expr.getArg(i), parameterNode(targetBoundary, target.captureParameterIndex(i)));
    }
  }

  /** The node of parameter {@code index}, or of the receiver for {@code RECEIVER}. */
  private static @Nullable Node parameterNode(Boundary target, int index) {
    return index == DynamicInvokeTarget.RECEIVER ? target.thisNode() : target.parameter(index);
  }

  private Optional<Boundary> boundary(MethodSignature method) {
    if (boundaryNodes == null) {
      boundaryNodes = new MethodBoundaryNodes(view, nodeFactory, this::body);
    }
    return boundaryNodes.of(method);
  }

  private Body body(SootMethod method) {
    return dynamicInvokeResolver.desugar(
        method, reflectionModel.resolve(method, method.getBody()), view);
  }
}
