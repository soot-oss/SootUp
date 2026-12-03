/* Qilin - a Java Pointer Analysis Framework
 * Copyright (C) 2021-2030 Qilin developers
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as
 * published by the Free Software Foundation, either version 3.0 of the
 * License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Lesser Public License for more details.
 *
 * You should have received a copy of the GNU General Lesser Public
 * License along with this program.  If not, see
 * <https://www.gnu.org/licenses/lgpl-3.0.en.html>.
 */

package qilin.core.solver;

import java.util.*;
import qilin.core.PTA;
import qilin.core.builder.CallGraphBuilder;
import qilin.core.builder.ExceptionHandler;
import qilin.core.builder.ImplicitCallSites;
import qilin.core.builder.MethodNodeFactory;
import qilin.core.builder.callgraph.Edge;
import qilin.core.builder.callgraph.Kind;
import qilin.core.context.Context;
import qilin.core.invokedynamic.LambdaMetafactoryModel;
import qilin.core.pag.*;
import qilin.util.JavaTypes;
import qilin.util.PagQueries;
import qilin.util.queue.ChunkedQueue;
import qilin.util.queue.QueueReader;
import qilin.util.sets.DoublePointsToSet;
import qilin.util.sets.P2SetVisitor;
import qilin.util.sets.PointsToSetInternal;
import sootup.callgraph.AbstractCallGraphAlgorithm;
import sootup.callgraph.invokedynamic.DynamicInvokeResolver;
import sootup.callgraph.invokedynamic.DynamicInvokeTarget;
import sootup.callgraph.scope.ExplorationVerdict;
import sootup.callgraph.scope.VirtualCallResolver;
import sootup.core.jimple.Jimple;
import sootup.core.jimple.basic.StmtPositionInfo;
import sootup.core.jimple.common.Local;
import sootup.core.jimple.common.expr.AbstractInstanceInvokeExpr;
import sootup.core.jimple.common.expr.AbstractInvokeExpr;
import sootup.core.jimple.common.expr.JDynamicInvokeExpr;
import sootup.core.jimple.common.stmt.InvokableStmt;
import sootup.core.jimple.common.stmt.JThrowStmt;
import sootup.core.jimple.common.stmt.Stmt;
import sootup.core.model.SootMethod;
import sootup.core.signatures.MethodSignature;
import sootup.core.signatures.MethodSubSignature;
import sootup.core.types.ClassType;
import sootup.core.types.Type;

public class Solver extends Propagator {
  private final TreeSet<ValNode> valNodeWorkList = new TreeSet<>();
  private final PAG pag;
  private final PTA pta;
  private final CallGraphBuilder cgb;
  private final ExceptionHandler eh;
  private final ChunkedQueue<ExceptionThrowSite> throwSiteQueue = new ChunkedQueue<>();
  private final ChunkedQueue<VirtualCallSite> virtualCallSiteQueue = new ChunkedQueue<>();
  private final ChunkedQueue<PagNode> edgeQueue = new ChunkedQueue<>();

  private final ChunkedQueue<ContextMethod> rmQueue = new ChunkedQueue<>();

  public Solver(PTA pta) {
    this.cgb = pta.getCgb();
    this.cgb.setRMQueue(rmQueue);
    this.pag = pta.getPag();
    this.pag.setEdgeQueue(edgeQueue);
    this.eh = pta.getExceptionHandler();
    this.pta = pta;
    this.cgb.getImplicitCalls().ifPresent(calls -> calls.setRegister(this::recordImplicitCall));
  }

  /**
   * Synthetic statements of implicit calls, recorded as call sites in {@link #processStmts}: they
   * arise while the call sites of a receiver are dispatched, and may have the same receiver.
   */
  private final List<ImplicitCallSite> pendingImplicitCalls = new ArrayList<>();

  private record ImplicitCallSite(ContextMethod m, InvokableStmt s) {}

  private void recordImplicitCall(ContextMethod m, InvokableStmt s) {
    pendingImplicitCalls.add(new ImplicitCallSite(m, s));
  }

  /** Records a synthetic statement of an implicit call as a virtual call site. */
  private void recordImplicitCallSite(ContextMethod m, InvokableStmt s) {
    AbstractInstanceInvokeExpr iie = (AbstractInstanceInvokeExpr) s.getInvokeExpr().orElseThrow();
    VarNode recNode = cgb.getReceiverVarNode(iie.getBase(), m);
    VirtualCallSite site =
        new VirtualCallSite(
            recNode, s, m, iie, iie.getMethodSignature().getSubSignature(), Edge.ieToKind(iie));
    if (cgb.recordVirtualCallSite(recNode, site)) {
      virtualCallSiteQueue.add(site);
    }
  }

  @Override
  public void propagate() {
    final QueueReader<ContextMethod> newRMs = rmQueue.reader();
    final QueueReader<PagNode> newPAGEdges = edgeQueue.reader();
    final QueueReader<ExceptionThrowSite> newThrows = throwSiteQueue.reader();
    final QueueReader<VirtualCallSite> newCalls = virtualCallSiteQueue.reader();
    cgb.initReachableMethods();
    processStmts(newRMs);
    pag.getAlloc().forEach((a, set) -> set.forEach(v -> propagatePTS(v, a)));
    solveWorkList(newRMs, newPAGEdges, newThrows, newCalls);
    // at a fixpoint, virtual calls without targets have receivers that no analyzed code creates;
    // their implicit invocations can reach new code
    while (cgb.getImplicitCalls().map(ImplicitCallSites::withoutTargets).orElse(false)) {
      flushImplicitCalls();
      activateConstraints(newCalls, newRMs, newThrows, newPAGEdges);
      solveWorkList(newRMs, newPAGEdges, newThrows, newCalls);
    }
  }

  /** Propagates the points-to sets until the work list is empty. */
  private void solveWorkList(
      QueueReader<ContextMethod> newRMs,
      QueueReader<PagNode> newPAGEdges,
      QueueReader<ExceptionThrowSite> newThrows,
      QueueReader<VirtualCallSite> newCalls) {
    while (!valNodeWorkList.isEmpty()) {
      ValNode curr = valNodeWorkList.pollFirst();
      // Step 1: Resolving Direct Constraints
      assert curr != null;
      final DoublePointsToSet pts = curr.getP2Set();
      final PointsToSetInternal newset = pts.getNewSet();
      pag.simpleLookup(curr).forEach(to -> propagatePTS(to, newset));

      if (curr instanceof VarNode) {
        VarNode mSrc = (VarNode) curr;
        // Step 1 continues.
        Collection<ExceptionThrowSite> throwSites = eh.throwSitesLookUp(mSrc);
        for (ExceptionThrowSite site : throwSites) {
          eh.exceptionDispatch(newset, site);
        }
        // Step 2: Resolving Indirect Constraints.
        handleStoreAndLoadOnBase(mSrc);
        // Step 3: Collecting New Constraints.
        Collection<VirtualCallSite> sites = cgb.callSitesLookUp(mSrc);
        for (VirtualCallSite site : sites) {
          cgb.virtualCallDispatch(newset, site);
        }
        processStmts(newRMs);
      }
      pts.flushNew();
      // Step 4: Activating New Constraints.
      activateConstraints(newCalls, newRMs, newThrows, newPAGEdges);
    }
  }

  public void processStmts(Iterator<ContextMethod> newRMs) {
    flushImplicitCalls();
    while (newRMs.hasNext()) {
      ContextMethod momc = newRMs.next();
      SootMethod method = momc.method();
      if (!pag.hasBody(method)) {
        continue;
      }
      MethodPAG mpag = pag.getMethodPAG(method);
      addToPAG(mpag, momc.context());
      // !FIXME in a context-sensitive pointer analysis, clinits in a method maybe added multiple
      // times.
      // add <clinit> found in the method to reachableMethods, subject to the configured
      // VirtualCallResolver admission check. Qilin doesn't track the statement that triggered a
      // given <clinit>, so a synthetic invoke stmt stands in for it - resolvers that only inspect
      // the callee (e.g. SuppressClinitCallResolver/AppOnlyClinitCallResolver) are unaffected.
      VirtualCallResolver clinitResolver = pta.getConfig().getClinitVirtualCallResolver();
      Iterator<SootMethod> it = mpag.triggeredClinits();
      while (it.hasNext()) {
        SootMethod sm = it.next();
        MethodSignature clinitSig = sm.getSignature();
        InvokableStmt syntheticTrigger =
            Jimple.newInvokeStmt(
                    Jimple.newStaticInvokeExpr(clinitSig, Collections.emptyList()),
                    StmtPositionInfo.getNoStmtPositionInfo())
                .asInvokableStmt();
        if (clinitResolver.tryAdvanceCall(method, clinitSig, syntheticTrigger)
            == ExplorationVerdict.STOP) {
          continue;
        }
        cgb.injectCallEdge(
            sm.getDeclaringClassType(), pta.parameterize(sm, pta.emptyContext()), Kind.CLINIT);
      }
      recordCallStmts(momc, mpag.getInvokeStmts());
      cgb.getImplicitCalls()
          .ifPresent(calls -> calls.record(momc, mpag.body, mpag.getInvokeStmts()));
      recordThrowStmts(momc, mpag.stmt2Handlers.keySet());
    }
    flushImplicitCalls();
  }

  private void flushImplicitCalls() {
    for (int i = 0; i < pendingImplicitCalls.size(); i++) {
      ImplicitCallSite site = pendingImplicitCalls.get(i);
      recordImplicitCallSite(site.m(), site.s());
    }
    pendingImplicitCalls.clear();
  }

  private void recordCallStmts(ContextMethod m, Collection<InvokableStmt> units) {
    for (final InvokableStmt s : units) {
      if (s.getInvokeExpr().isPresent()) {
        AbstractInvokeExpr ie = s.getInvokeExpr().get();
        if (ie instanceof AbstractInstanceInvokeExpr) {
          AbstractInstanceInvokeExpr iie = (AbstractInstanceInvokeExpr) ie;
          Local receiver = iie.getBase();
          VarNode recNode = cgb.getReceiverVarNode(receiver, m);
          MethodSubSignature subSig = iie.getMethodSignature().getSubSignature();
          VirtualCallSite virtualCallSite =
              new VirtualCallSite(recNode, s, m, iie, subSig, Edge.ieToKind(iie));
          if (cgb.recordVirtualCallSite(recNode, virtualCallSite)) {
            virtualCallSiteQueue.add(virtualCallSite);
          }
        } else if (ie instanceof JDynamicInvokeExpr die) {
          recordDynamicInvoke(m, s, die);
        } else {
          MethodSignature tgtSig = ie.getMethodSignature();
          // JVM lookup from the named owner: inherited statics (invokestatic Sub.m, m in Super),
          // static polymorphic (MethodHandle.linkToStatic)
          Optional<? extends SootMethod> otgt = cgb.getMethodLookup().find(tgtSig);
          if (otgt.isPresent()) {
            cgb.addStaticEdge(m, s, otgt.get(), Edge.ieToKind(ie));
          }
        }
      }
    }
  }

  /**
   * Calls the {@link DynamicInvokeResolver#creationSiteTargets creation-site targets} from the
   * invokedynamic statement. Lambda bodies are called where their object is called ({@link
   * LambdaMetafactoryModel}, {@code CallGraphBuilder#dispatch}).
   */
  private void recordDynamicInvoke(ContextMethod m, InvokableStmt s, JDynamicInvokeExpr die) {
    if (!pta.getConfig().isResolveDynamicInvoke()) {
      return;
    }
    for (DynamicInvokeTarget target :
        pta.getConfig().getDynamicInvokeResolver().creationSiteTargets(die)) {
      MethodSignature sig =
          AbstractCallGraphAlgorithm.resolveConcreteDispatch(pta.getView(), target.method())
              .orElse(target.method());
      pta.getView().getMethod(sig).ifPresent(tgt -> cgb.addDynamicInvokeEdge(m, s, tgt, target));
    }
  }

  private void recordThrowStmts(ContextMethod m, Collection<Stmt> stmts) {
    for (final Stmt stmt : stmts) {
      SootMethod sm = m.method();
      MethodPAG mpag = pag.getMethodPAG(sm);
      MethodNodeFactory nodeFactory = mpag.nodeFactory();
      PagNode src;
      if (stmt.isInvokableStmt() && stmt.asInvokableStmt().getInvokeExpr().isPresent()) {
        src = nodeFactory.makeInvokeStmtThrowVarNode(stmt, sm);
      } else {
        assert stmt instanceof JThrowStmt;
        JThrowStmt ts = (JThrowStmt) stmt;
        src = nodeFactory.getNode(ts.getOp());
      }
      VarNode throwNode = (VarNode) pta.parameterize(src, m.context());
      ExceptionThrowSite throwSite = new ExceptionThrowSite(throwNode, stmt, m);
      if (eh.addThrowSite(throwNode, throwSite)) {
        throwSiteQueue.add(throwSite);
      }
    }
  }

  private void addToPAG(MethodPAG mpag, Context cxt) {
    Set<Context> contexts =
        pag.getMethod2ContextsMap().computeIfAbsent(mpag, k1 -> new HashSet<>());
    if (!contexts.add(cxt)) {
      return;
    }
    for (QueueReader<PagNode> reader = mpag.getInternalReader().clone(); reader.hasNext(); ) {
      PagNode from = reader.next();
      PagNode to = reader.next();
      if (from instanceof AllocNode) {
        AllocNode heap = (AllocNode) from;
        from = pta.heapAbstractor().abstractHeap(heap);
      }
      if (from instanceof AllocNode && to instanceof GlobalVarNode) {
        pag.addGlobalPAGEdge(from, to);
      } else {
        from = pta.parameterize(from, cxt);
        to = pta.parameterize(to, cxt);
        if (from instanceof AllocNode) {
          handleImplicitCallToFinalizerRegister((AllocNode) from);
        }
        pag.addEdge(from, to);
      }
    }
  }

  // handle implicit calls to java.lang.ref.Finalizer.register by the JVM.
  // please refer to library/finalization.logic in doop.
  private void handleImplicitCallToFinalizerRegister(AllocNode heap) {
    if (supportFinalize(heap)) {
      SootMethod rm =
          pta.getScene()
              .getMethod(
                  pta.getView()
                      .getIdentifierFactory()
                      .parseMethodSignature(
                          "<java.lang.ref.Finalizer: void register(java.lang.Object)>"));
      MethodPAG tgtmpag = pag.getMethodPAG(rm);
      MethodNodeFactory tgtnf = tgtmpag.nodeFactory();
      PagNode parm = tgtnf.caseParm(0);
      Context calleeContext = pta.emptyContext();
      AllocNode baseHeap = heap.base();
      parm = pta.parameterize(parm, calleeContext);
      pag.addEdge(heap, parm);
      cgb.injectCallEdge(baseHeap, pta.parameterize(rm, calleeContext), Kind.STATIC);
    }
  }

  private boolean supportFinalize(AllocNode heap) {
    MethodSubSignature sigFinalize =
        pta.getView().getIdentifierFactory().parseMethodSubSignature("void finalize()");
    Type type = heap.getType();
    if (type instanceof ClassType && type != JavaTypes.OBJECT) {
      ClassType refType = (ClassType) type;
      SootMethod finalizeMethod = cgb.resolveNonSpecial(refType, sigFinalize);
      if (finalizeMethod != null
          && finalizeMethod.toString().equals("<java.lang.Object: void finalize()>")) {
        return false;
      }
      return finalizeMethod != null;
    }
    return false;
  }

  private void handleStoreAndLoadOnBase(VarNode base) {
    for (final FieldRefNode fr : base.getAllFieldRefs()) {
      for (final VarNode v : pag.storeInvLookup(fr)) {
        handleStoreEdge(base.getP2Set().getNewSet(), fr.getField(), v);
      }
      for (final VarNode to : pag.loadLookup(fr)) {
        handleLoadEdge(base.getP2Set().getNewSet(), fr.getField(), to);
      }
    }
  }

  private void handleStoreEdge(PointsToSetInternal baseHeaps, SparkField field, ValNode from) {
    baseHeaps.forall(
        new P2SetVisitor(pta) {
          public void visit(PagNode n) {
            if (disallowStoreOrLoadOn((AllocNode) n)) {
              return;
            }
            final FieldValNode fvn = pag.makeFieldValNode(field);
            final ValNode oDotF =
                (ValNode) pta.parameterize(fvn, PagQueries.plusplusOp((AllocNode) n));
            pag.addEdge(from, oDotF);
          }
        });
  }

  private void handleLoadEdge(PointsToSetInternal baseHeaps, SparkField field, ValNode to) {
    baseHeaps.forall(
        new P2SetVisitor(pta) {
          public void visit(PagNode n) {
            if (disallowStoreOrLoadOn((AllocNode) n)) {
              return;
            }
            final FieldValNode fvn = pag.makeFieldValNode(field);
            final ValNode oDotF =
                (ValNode) pta.parameterize(fvn, PagQueries.plusplusOp((AllocNode) n));
            pag.addEdge(oDotF, to);
          }
        });
  }

  private void activateConstraints(
      QueueReader<VirtualCallSite> newCalls,
      QueueReader<ContextMethod> newRMs,
      QueueReader<ExceptionThrowSite> newThrows,
      QueueReader<PagNode> addedEdges) {
    while (newCalls.hasNext()) {
      while (newCalls.hasNext()) {
        final VirtualCallSite site = newCalls.next();
        final VarNode receiver = site.recNode();
        cgb.virtualCallDispatch(receiver.getP2Set().getOldSet(), site);
      }
      processStmts(newRMs); // may produce new calls, thus an out-loop is a must.
    }

    while (newThrows.hasNext()) {
      final ExceptionThrowSite ets = newThrows.next();
      final VarNode throwNode = ets.getThrowNode();
      eh.exceptionDispatch(throwNode.getP2Set().getOldSet(), ets);
    }
    /*
     * there are some actual parameter to formal parameter edges whose source nodes are not in the worklist.
     * For this case, we should use the following loop to update the target nodes and insert the
     * target nodes into the worklist if nesseary.
     * */
    while (addedEdges.hasNext()) {
      final PagNode addedSrc = addedEdges.next();
      final PagNode addedTgt = addedEdges.next();
      if (addedSrc instanceof VarNode && addedTgt instanceof VarNode
          || addedSrc instanceof ContextField
          || addedTgt instanceof ContextField) { // x = y; x = o.f; o.f = y;
        final ValNode srcv = (ValNode) addedSrc;
        final ValNode tgtv = (ValNode) addedTgt;
        propagatePTS(tgtv, srcv.getP2Set().getOldSet());
      } else if (addedSrc instanceof FieldRefNode) {
        final FieldRefNode srcfrn = (FieldRefNode) addedSrc; // b = a.f
        handleLoadEdge(
            srcfrn.getBase().getP2Set().getOldSet(), srcfrn.getField(), (ValNode) addedTgt);
      } else if (addedTgt instanceof FieldRefNode) {
        final FieldRefNode tgtfrn = (FieldRefNode) addedTgt; // a.f = b;
        handleStoreEdge(
            tgtfrn.getBase().getP2Set().getOldSet(), tgtfrn.getField(), (ValNode) addedSrc);
      } else if (addedSrc instanceof AllocNode) { // alloc x = new T;
        propagatePTS((VarNode) addedTgt, (AllocNode) addedSrc);
      }
    }
  }

  protected void propagatePTS(final ValNode pointer, PointsToSetInternal other) {
    final DoublePointsToSet addTo = pointer.getP2Set();
    P2SetVisitor p2SetVisitor =
        new P2SetVisitor(pta) {
          @Override
          public void visit(PagNode n) {
            if (addWithTypeFiltering(addTo, pointer.getType(), n)) {
              returnValue = true;
            }
          }
        };
    other.forall(p2SetVisitor);
    if (p2SetVisitor.getReturnValue()) {
      valNodeWorkList.add(pointer);
    }
  }

  protected void propagatePTS(final ValNode pointer, AllocNode heap) {
    if (addWithTypeFiltering(pointer.getP2Set(), pointer.getType(), heap)) {
      valNodeWorkList.add(pointer);
    }
  }

  // we do not allow store to and load from constant heap/empty array.
  private boolean disallowStoreOrLoadOn(AllocNode heap) {
    return heap.base().isEmptyArray();
  }

  private boolean addWithTypeFiltering(PointsToSetInternal pts, Type type, PagNode node) {
    if (JavaTypes.castNeverFails(pta.getView(), node.getType(), type)) {
      return pts.add(node.getNumber());
    }
    return false;
  }
}
