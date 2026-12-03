package sootup.callgraph.implicit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import sootup.callgraph.CallGraph;
import sootup.callgraph.CallGraphConfig;
import sootup.callgraph.config.CallGraphConfigBuilder;
import sootup.core.inputlocation.AnalysisInputLocation;
import sootup.core.jimple.common.expr.AbstractInstanceInvokeExpr;
import sootup.core.jimple.common.expr.AbstractInvokeExpr;
import sootup.core.jimple.common.stmt.InvokableStmt;
import sootup.core.jimple.common.stmt.Stmt;
import sootup.core.model.SourceType;
import sootup.core.signatures.MethodSignature;
import sootup.java.bytecode.frontend.inputlocation.DefaultRuntimeAnalysisInputLocation;
import sootup.java.bytecode.frontend.inputlocation.JavaClassPathAnalysisInputLocation;
import sootup.java.core.views.JavaView;

@Tag("Java8")
public class ImplicitCallModelTest {

  private static final String CLASS_PATH = "src/test/resources/callgraph/ImplicitModel/binary";

  private final JavaView view = createView();
  private final MethodSignature main =
      view.getIdentifierFactory()
          .getMethodSignature(
              view.getIdentifierFactory().getClassType("im.ImplicitModel"),
              view.getIdentifierFactory().getMainSubSignature());

  private static JavaView createView() {
    List<AnalysisInputLocation> inputLocations = new ArrayList<>();
    inputLocations.add(
        new DefaultRuntimeAnalysisInputLocation(SourceType.Library, Collections.emptyList()));
    inputLocations.add(
        new JavaClassPathAnalysisInputLocation(
            CLASS_PATH, SourceType.Application, Collections.emptyList()));
    return new JavaView(inputLocations);
  }

  private MethodSignature sig(String signature) {
    return view.getIdentifierFactory().parseMethodSignature(signature);
  }

  private CallGraphConfigBuilder builder(Optional<ImplicitCallModel> model) {
    CallGraphConfigBuilder builder =
        CallGraphConfig.builder().view(view).entryPoints(Collections.singletonList(main));
    model.ifPresent(builder::implicitCallModel);
    return builder;
  }

  private List<CallGraph> callGraphs(Optional<ImplicitCallModel> model) {
    return List.of(
        builder(model).cha().build().computeCallGraph(),
        builder(model).rta().build().computeCallGraph());
  }

  /** The call statement in main that invokes the given method */
  private InvokableStmt callSite(String invoked) {
    MethodSignature invokedSig = sig(invoked);
    for (Stmt stmt : view.getMethod(main).get().getBody().getStmts()) {
      if (stmt.isInvokableStmt()) {
        Optional<AbstractInvokeExpr> expr = stmt.asInvokableStmt().getInvokeExpr();
        if (expr.isPresent() && expr.get().getMethodSignature().equals(invokedSig)) {
          return stmt.asInvokableStmt();
        }
      }
    }
    throw new AssertionError("no call of " + invoked);
  }

  /** The statements of the calls from main to the given target */
  private Set<InvokableStmt> callSitesOf(CallGraph cg, String target) {
    MethodSignature targetSig = sig(target);
    return cg.callsFrom(main).stream()
        .filter(call -> call.targetMethodSignature().equals(targetSig))
        .map(CallGraph.Call::invokableStmt)
        .collect(Collectors.toSet());
  }

  @Test
  public void threadStartCallsRunAtTheStartStatements() {
    // default model: Thread.start() calls run() on the thread
    for (CallGraph cg : callGraphs(Optional.empty())) {
      // MyThread.run() can be called by both starts, as "thread" is a Thread
      assertEquals(
          Set.of(
              callSite("<im.MyThread: void start()>"),
              callSite("<java.lang.Thread: void start()>")),
          callSitesOf(cg, "<im.MyThread: void run()>"));
    }
  }

  @Test
  public void implicitCallsAreAttributedToStatementsOfTheBody() {
    Set<Stmt> body = Collections.newSetFromMap(new IdentityHashMap<>());
    body.addAll(view.getMethod(main).get().getBody().getStmts());
    for (CallGraph cg : callGraphs(Optional.of(ImplicitCallModel.jdk()))) {
      for (CallGraph.Call call : cg.callsFrom(main)) {
        assertTrue(body.contains(call.invokableStmt()), call.toString());
        assertTrue(call.getLineNumber() > 0, call.toString());
      }
    }
  }

  @Test
  public void jdkModelCallsRunnablesOfThreadsExecutorsAndPrivilegedActions() {
    List<CallGraph> callGraphs = callGraphs(Optional.of(ImplicitCallModel.jdk()));
    // CHA dispatches execute() to the runtime's executors, which are not analyzed; RTA only to the
    // instantiated DirectExecutor, whose execute() is analyzed and does not run the task
    assertEquals(
        Set.of(callSite("<java.util.concurrent.Executor: void execute(java.lang.Runnable)>")),
        callSitesOf(callGraphs.get(0), "<im.Task: void run()>"));
    assertTrue(callSitesOf(callGraphs.get(1), "<im.Task: void run()>").isEmpty());
    for (CallGraph cg : callGraphs) {
      assertEquals(
          Set.of(callSite("<java.lang.Thread: void start()>")),
          callSitesOf(cg, "<im.ThreadRunnable: void run()>"));
      assertEquals(
          Set.of(
              callSite(
                  "<java.security.AccessController: java.lang.Object"
                      + " doPrivileged(java.security.PrivilegedAction)>")),
          callSitesOf(cg, "<im.Action: java.lang.Object run()>"));
      // the start of a Thread subclass is still modeled
      assertTrue(
          callSitesOf(cg, "<im.MyThread: void run()>")
              .contains(callSite("<im.MyThread: void start()>")));
    }
  }

  @Test
  public void implicitCallsCarryTheirInvocation() {
    InvokableStmt start = callSite("<java.lang.Thread: void start()>");
    AbstractInstanceInvokeExpr startExpr =
        (AbstractInstanceInvokeExpr) start.getInvokeExpr().orElseThrow();
    for (CallGraph cg : callGraphs(Optional.of(ImplicitCallModel.jdk()))) {
      CallGraph.Call runnableRun =
          cg.callsFrom(main).stream()
              .filter(
                  call ->
                      call.targetMethodSignature().equals(sig("<im.ThreadRunnable: void run()>")))
              .findFirst()
              .orElseThrow();
      assertTrue(runnableRun.isImplicit());
      // run() on the Runnable passed to the thread's constructor, not on the thread
      assertEquals("run", runnableRun.implicitInvocation().getMethodSignature().getName());
      assertFalse(runnableRun.implicitInvocation().getBase().equivTo(startExpr.getBase()));
      // still found as a call at the statement
      assertTrue(cg.containsCall(main, runnableRun.targetMethodSignature(), start));
      assertFalse(
          cg.containsCall(new CallGraph.Call(main, runnableRun.targetMethodSignature(), start)),
          "only implicitly");
      // the call the statement makes itself is not implicit
      assertTrue(
          cg.callsFrom(main).stream()
              .filter(
                  call ->
                      call.targetMethodSignature().equals(sig("<java.lang.Thread: void start()>")))
              .noneMatch(CallGraph.Call::isImplicit));
    }
  }

  @Test
  public void defaultModelOnlyCallsTheThreadItself() {
    for (CallGraph cg : callGraphs(Optional.empty())) {
      assertTrue(callSitesOf(cg, "<im.ThreadRunnable: void run()>").isEmpty());
      assertTrue(callSitesOf(cg, "<im.Task: void run()>").isEmpty());
    }
  }

  @Test
  public void noneModelHasNoImplicitCalls() {
    for (CallGraph cg : callGraphs(Optional.of(ImplicitCallModel.none()))) {
      assertTrue(callSitesOf(cg, "<im.MyThread: void run()>").isEmpty());
    }
  }

  @Test
  public void readsSootVirtualEdges() throws IOException {
    String xml =
        """
        <virtualedges>
          <edge type="THREAD">
            <source declaringclass="java.lang.Thread" invoketype="instance" subsignature="void start()"/>
            <targets>
              <direct subsignature="void run()" target-position="base"/>
              <indirect subsignature="void &lt;init&gt;(java.lang.Runnable)" target-position="base">
                <direct index="0" subsignature="void run()" target-position="argument"/>
              </indirect>
            </targets>
          </edge>
          <edge>
            <source invoketype="static" signature="&lt;a.B: void post(java.lang.Runnable,java.lang.Object)&gt;"/>
            <targets>
              <direct index="0" declaringclass="java.lang.Runnable" subsignature="void run()" target-position="argument">
                <parameterMappings><direct sourceIdx="1" targetIdx="0"/></parameterMappings>
              </direct>
            </targets>
          </edge>
          <edge>
            <source declaringclass="java.util.List" invoketype="instance" subsignature="java.util.Spliterator spliterator()"/>
            <targets><deferred position="return"/></targets>
          </edge>
        </virtualedges>
        """;
    List<ImplicitCall> rules =
        SootVirtualEdgesReader.read(
            new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)),
            view.getIdentifierFactory());

    assertEquals(3, rules.size());

    ImplicitCall thread = rules.get(0);
    assertFalse(thread.staticSource());
    assertEquals(sig("<java.lang.Thread: void start()>"), thread.source());
    assertEquals(
        new ImplicitCallTarget.Direct(
            ImplicitCallTarget.RECEIVER,
            view.getIdentifierFactory().parseMethodSubSignature("void run()")),
        thread.targets().get(0));
    ImplicitCallTarget.Indirect indirect = (ImplicitCallTarget.Indirect) thread.targets().get(1);
    assertEquals(ImplicitCallTarget.RECEIVER, indirect.position());
    assertEquals(0, indirect.targets().get(0).position());

    ImplicitCall post = rules.get(1);
    assertTrue(post.staticSource());
    assertEquals(sig("<a.B: void post(java.lang.Runnable,java.lang.Object)>"), post.source());
    ImplicitCallTarget.Direct direct = (ImplicitCallTarget.Direct) post.targets().get(0);
    assertEquals(0, direct.position());
    assertEquals(
        view.getIdentifierFactory().getClassType("java.lang.Runnable"), direct.declaringClass());
    assertEquals(Map.of(1, 0), direct.parameterMapping());

    // the deferred target: List.spliterator() returns an object of its return type
    ImplicitCall spliterator = rules.get(2);
    assertEquals(
        sig("<java.util.List: java.util.Spliterator spliterator()>"), spliterator.source());
    assertEquals(List.of(new ImplicitCallTarget.Returned(null)), spliterator.targets());
  }

  @Test
  public void rulesThatSootRejectsAreSkipped() throws IOException {
    String xml =
        """
        <virtualedges>
          <edge>
            <source declaringclass="java.lang.StringBuilder" subsignature="java.lang.StringBuilder append(java.lang.Object)"/>
            <targets><direct index="0" subsignature="java.lang.String toString()" target-position="argument"/></targets>
          </edge>
          <edge>
            <source invoketype="instance" subsignature="java.lang.StringBuilder append(java.lang.Object)"/>
            <targets><direct index="0" subsignature="java.lang.String toString()" target-position="argument"/></targets>
          </edge>
          <edge>
            <source declaringclass="java.util.concurrent.Executor" invoketype="instance" subsignature="void execute(java.lang.Runnable)"/>
            <targets><direct index="0" subsignature="void run()" target-position="argument"/></targets>
          </edge>
        </virtualedges>
        """;
    List<ImplicitCall> rules =
        SootVirtualEdgesReader.read(
            new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)),
            view.getIdentifierFactory());

    // Soot's VirtualEdgesSummaries rejects a source without invoketype or declaring class
    assertEquals(1, rules.size());
    assertEquals(
        sig("<java.util.concurrent.Executor: void execute(java.lang.Runnable)>"),
        rules.get(0).source());
  }

  @Test
  public void readRulesBuildTheSameCallGraphAsTheJdkModel() throws IOException {
    String xml =
        """
        <virtualedges>
          <edge>
            <source declaringclass="java.util.concurrent.Executor" invoketype="instance" subsignature="void execute(java.lang.Runnable)"/>
            <targets><direct index="0" subsignature="void run()" target-position="argument"/></targets>
          </edge>
        </virtualedges>
        """;
    ImplicitCallModel model =
        ImplicitCallModel.of(
            SootVirtualEdgesReader.read(
                new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)),
                view.getIdentifierFactory()));
    // CHA, as RTA follows the instantiated DirectExecutor's execute(), see the JDK model's test
    assertEquals(
        Set.of(callSite("<java.util.concurrent.Executor: void execute(java.lang.Runnable)>")),
        callSitesOf(callGraphs(Optional.of(model)).get(0), "<im.Task: void run()>"));
  }

  @Test
  public void requiredTypeIsTheDeclaringClassOfTargetsWithoutOne() throws IOException {
    String xml =
        """
        <virtualedges>
          <edge type="EXECUTOR" requiredType="java.lang.Runnable">
            <source declaringclass="java.util.concurrent.Executor" invoketype="instance" subsignature="void execute(java.lang.Runnable)"/>
            <targets>
              <direct index="0" subsignature="void run()" target-position="argument"/>
              <direct index="0" declaringclass="im.Task" subsignature="void run()" target-position="argument"/>
            </targets>
          </edge>
        </virtualedges>
        """;
    List<ImplicitCallTarget> targets =
        SootVirtualEdgesReader.read(
                new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)),
                view.getIdentifierFactory())
            .get(0)
            .targets();
    assertEquals(
        view.getIdentifierFactory().getClassType("java.lang.Runnable"),
        ((ImplicitCallTarget.Direct) targets.get(0)).declaringClass());
    // a declaring class of the target itself takes precedence
    assertEquals(
        view.getIdentifierFactory().getClassType("im.Task"),
        ((ImplicitCallTarget.Direct) targets.get(1)).declaringClass());
  }
}
