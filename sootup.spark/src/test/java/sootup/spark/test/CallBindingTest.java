package sootup.spark.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import sootup.callgraph.CallGraph;
import sootup.callgraph.ClassHierarchyAnalysisAlgorithm;
import sootup.callgraph.reflection.TamiflexReflectionModel;
import sootup.core.jimple.common.Local;
import sootup.core.jimple.common.Value;
import sootup.core.jimple.common.constant.StringConstant;
import sootup.core.jimple.common.expr.JNewExpr;
import sootup.core.jimple.common.stmt.JAssignStmt;
import sootup.core.model.Body;
import sootup.core.signatures.MethodSignature;
import sootup.core.types.ClassType;
import sootup.java.bytecode.frontend.inputlocation.DefaultRuntimeAnalysisInputLocation;
import sootup.java.bytecode.frontend.inputlocation.JavaClassPathAnalysisInputLocation;
import sootup.java.core.views.JavaView;
import sootup.spark.Engine;
import sootup.spark.IncrementalPointsToAnalysis;
import sootup.spark.PAG;
import sootup.spark.PAGEdge;
import sootup.spark.PointsToAnalysis;
import sootup.spark.Spark;
import sootup.spark.SparkOptions;
import sootup.spark.node.Node;
import sootup.spark.node.VariableNode;

/** Which objects calls pass to the methods they run, and which object a constant is. */
public class CallBindingTest {

  @BeforeEach
  public void reset() {
    Engine.resetAllocCount();
  }

  /** The main method of the class */
  private static MethodSignature main(String className) {
    return SparkTestUtil.idFactory.getMethodSignature(
        SparkTestUtil.idFactory.getClassType(className),
        SparkTestUtil.idFactory.getMainSubSignature());
  }

  /** A method of the class, e.g. with the sub signature {@code void run()} */
  private static MethodSignature method(String className, String subSignature) {
    return SparkTestUtil.idFactory.parseMethodSignature(
        "<" + className + ": " + subSignature + ">");
  }

  /** The result for the main method of the class, with default options */
  private static PointsToAnalysis analyze(String className, boolean onTheFly) {
    return Spark.builder()
        .view(SparkTestUtil.view)
        .entryPoints(List.of(main(className)))
        .sparkOptions(SparkOptions.builder().onFlyCallGraph(onTheFly).build())
        .build()
        .getPointsToAnalysis();
  }

  /** The body of the method, as the view gives it */
  private static Body body(MethodSignature method) {
    return SparkTestUtil.view.getMethod(method).orElseThrow().getBody();
  }

  /** The local of the method with the name */
  private static Local local(MethodSignature method, String name) {
    return body(method).getLocals().stream()
        .filter(l -> l.getName().equals(name))
        .findFirst()
        .orElseThrow(() -> new AssertionError("no local " + name + " in " + body(method)));
  }

  /** The types of the objects that the local of the method points to */
  private static Set<String> types(PointsToAnalysis pta, MethodSignature method, String local) {
    return pta.reachingObjects(local(method, local), method).stream()
        .map(o -> o.getType().toString())
        .collect(Collectors.toSet());
  }

  /** A Derived runs its own version of the method, so it is never {@code this} in Base. */
  @Test
  public void thisIsOnlyWhatRunsTheMethod() {
    PointsToAnalysis pta = analyze("ReceiverObjects", true);
    MethodSignature base = method("ReceiverObjects$Base", "java.lang.Object self()");
    assertEquals(Set.of("ReceiverObjects$Base"), types(pta, base, "this"));
    MethodSignature derived = method("ReceiverObjects$Derived", "java.lang.Object self()");
    assertEquals(Set.of("ReceiverObjects$Derived"), types(pta, derived, "this"));
    assertEquals(
        Set.of("ReceiverObjects$Base", "java.lang.Object[]"),
        types(pta, main("ReceiverObjects"), "fromEither"));
  }

  /**
   * The graph still shows that the receiver flows to {@code this}, though only in part: as an edge
   * of type {@code RECEIVER}.
   */
  @Test
  public void receiverEdgeIsInThePag() {
    Spark spark =
        Spark.builder()
            .view(SparkTestUtil.view)
            .entryPoints(List.of(main("ReceiverObjects")))
            .sparkOptions(SparkOptions.builder().onFlyCallGraph(true).build())
            .build();
    spark.solve();
    MethodSignature base = method("ReceiverObjects$Base", "java.lang.Object self()");
    var graph = spark.getPag().getDelegate();
    boolean found = false;
    for (var edges = graph.edgeIterator(); edges.hasNext(); ) {
      var edge = edges.next();
      var source = graph.getVertexLabel(edge.source());
      var target = graph.getVertexLabel(edge.target());
      found |=
          base.equals(target.getContainingMethodSig())
              && main("ReceiverObjects").equals(source.getContainingMethodSig())
              && graph.getEdgeLabel(edge.source(), edge.target()).getEdgeType()
                  == PAGEdge.EdgeType.RECEIVER;
    }
    assertTrue(found);
  }

  /** Equal string constants are the same object, JLS 3.10.5 */
  @ParameterizedTest(name = "onTheFly={0}")
  @ValueSource(booleans = {false, true})
  public void equalConstantsAlias(boolean onTheFly) {
    PointsToAnalysis pta = analyze("ReceiverObjects", onTheFly);
    MethodSignature main = main("ReceiverObjects");
    var first = pta.reachingObjects(local(main, "first"), main);
    assertEquals(1, first.size());
    assertEquals(first, pta.reachingObjects(local(main, "second"), main));
    var other = pta.reachingObjects(local(main, "other"), main);
    assertEquals(1, other.size());
    assertFalse(first.containsAll(other));
  }

  /** An allocation expression stands for the object that the variable it is assigned to gets. */
  @ParameterizedTest(name = "onTheFly={0}")
  @ValueSource(booleans = {false, true})
  public void queriesOnExpressionsFindTheirObject(boolean onTheFly) {
    MethodSignature main = main("ReceiverObjects");
    PointsToAnalysis pta = analyze("ReceiverObjects", onTheFly);
    int checked = 0;
    for (var stmt : body(main).getStmts()) {
      if (stmt instanceof JAssignStmt assign && assign.getLeftOp() instanceof Local left) {
        Value right = assign.getRightOp();
        if (right instanceof JNewExpr || right instanceof StringConstant) {
          assertTrue(
              pta.reachingObjects(left, main).containsAll(pta.reachingObjects(right, main)),
              stmt.toString());
          checked++;
        }
      }
    }
    assertTrue(checked >= 2);
  }

  /** Two calls of the same signature, each on a receiver with one known type */
  @ParameterizedTest(name = "onTheFly={0}")
  @ValueSource(booleans = {false, true})
  public void callsOfOneSignatureAreKeptApart(boolean onTheFly) {
    PointsToAnalysis pta = analyze("CallSites", onTheFly);
    MethodSignature main = main("CallSites");
    assertEquals(Set.of("java.lang.StringBuilder"), types(pta, main, "fromStrings"));
    assertEquals(Set.of("java.lang.Object[]"), types(pta, main, "fromNumbers"));
  }

  /**
   * A call graph built on another view has other instances of the statements. Its calls are bound
   * at the equivalent statements, so the two calls stay apart as with Spark's own call graph.
   */
  @Test
  public void callGraphOfAnotherViewIsMatchedByEquivalentStatements() {
    JavaView otherView =
        new JavaView(new JavaClassPathAnalysisInputLocation("src/test/resources/pta/binary"));
    MethodSignature main = main("CallSites");
    CallGraph otherCallGraph =
        new ClassHierarchyAnalysisAlgorithm(otherView).initialize(List.of(main));
    PointsToAnalysis pta =
        Spark.builder()
            .view(SparkTestUtil.view)
            .callGraph(otherCallGraph)
            .build()
            .getPointsToAnalysis();
    assertEquals(Set.of("java.lang.StringBuilder"), types(pta, main, "fromStrings"));
    assertEquals(Set.of("java.lang.Object[]"), types(pta, main, "fromNumbers"));
  }

  /** Methods are called on class constants; equal ones are the same object. */
  @ParameterizedTest(name = "onTheFly={0}")
  @ValueSource(booleans = {false, true})
  public void classConstantsAreObjects(boolean onTheFly) {
    PointsToAnalysis pta = analyze("ClassConstants", onTheFly);
    MethodSignature main = main("ClassConstants");
    var type = pta.reachingObjects(local(main, "type"), main);
    assertEquals(1, type.size());
    assertEquals(type, pta.reachingObjects(local(main, "same"), main));
    var array = pta.reachingObjects(local(main, "array"), main);
    assertEquals(1, array.size());
    assertFalse(type.containsAll(array));
  }

  /** If the class java.lang.Class is in the view, the calls on a class constant are resolved. */
  @ParameterizedTest(name = "onTheFly={0}")
  @ValueSource(booleans = {false, true})
  public void callsOnClassConstantsAreResolved(boolean onTheFly) {
    JavaView view =
        new JavaView(
            List.of(
                new DefaultRuntimeAnalysisInputLocation(),
                new JavaClassPathAnalysisInputLocation("src/test/resources/pta/binary")));
    MethodSignature main = main("ClassConstants");
    Spark spark =
        Spark.builder()
            .view(view)
            .entryPoints(List.of(main))
            .sparkOptions(SparkOptions.builder().onFlyCallGraph(onTheFly).build())
            .build();
    assertTrue(
        spark.getCallGraph().callsFrom(main).stream()
            .map(CallGraph.Call::targetMethodSignature)
            .anyMatch(method("java.lang.Class", "boolean desiredAssertionStatus()")::equals));
  }

  /** A reflective call unboxes the objects that it passes to primitive parameters. */
  @ParameterizedTest(name = "onTheFly={0}")
  @ValueSource(booleans = {false, true})
  public void primitiveVariablesHoldNoObjects(boolean onTheFly, @TempDir Path dir)
      throws IOException {
    MethodSignature target = method("ReflectivePrimitive", "void target(int,java.lang.Object)");
    Path log =
        Files.writeString(
            dir.resolve("refl.log"),
            "Method.invoke;" + target + ";ReflectivePrimitive.main;;isAccessible=false;\n");
    MethodSignature main = main("ReflectivePrimitive");
    PointsToAnalysis pta =
        Spark.builder()
            .view(SparkTestUtil.view)
            .entryPoints(List.of(main))
            .sparkOptions(SparkOptions.builder().onFlyCallGraph(onTheFly).build())
            .reflectionModel(new TamiflexReflectionModel(SparkTestUtil.view, log))
            .build()
            .getPointsToAnalysis();
    assertEquals(Set.of("java.lang.Object"), types(pta, target, "sameObject"));
    assertEquals(Set.of(), types(pta, target, "number"));
    assertEquals(Set.of(), types(pta, target, "sameNumber"));
  }

  /** With this option, both sides of an assignment are equal, also a receiver and {@code this}. */
  @Test
  public void bidirectionalEdgesIncludeTheReceiver() {
    MethodSignature main = main("ReceiverObjects");
    PointsToAnalysis pta =
        Spark.builder()
            .view(SparkTestUtil.view)
            .entryPoints(List.of(main))
            .sparkOptions(
                SparkOptions.builder()
                    .onFlyCallGraph(true)
                    .simpleEdgesBidirectional(true)
                    .ignoreTypes(true)
                    .build())
            .build()
            .getPointsToAnalysis();
    MethodSignature base = method("ReceiverObjects$Base", "java.lang.Object self()");
    assertTrue(types(pta, base, "this").contains("ReceiverObjects$Derived"));
  }

  /**
   * Each object is passed on once, not the whole points-to set whenever it grows: that would take
   * time quadratic in the number of objects. This takes well below a second.
   */
  @Test
  public void growingSetsArePropagatedIncrementally() {
    MethodSignature main = main("ReceiverObjects");
    ClassType type = SparkTestUtil.idFactory.getClassType("java.lang.Object");
    List<Node> chain = new ArrayList<>();
    for (int i = 0; i < 300; i++) {
      chain.add(VariableNode.builder().name("v" + i).type(type).containingMethodSig(main).build());
    }
    IncrementalPointsToAnalysis pta =
        new IncrementalPointsToAnalysis(new PAG(SparkOptions.builder().build()));
    for (int i = 1; i < chain.size(); i++) {
      pta.addEdge(chain.get(i - 1), chain.get(i));
    }
    int objects = 4000;
    assertTimeoutPreemptively(
        Duration.ofSeconds(15),
        () -> {
          for (long i = 0; i < objects; i++) {
            pta.addEdge(SparkTestUtil.alloc(type, i, main), chain.get(0));
            pta.propagate();
          }
        });
    assertEquals(objects, pta.reachingObjects(chain.get(chain.size() - 1)).size());
  }
}
