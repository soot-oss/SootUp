package sootup.spark;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import sootup.core.jimple.common.Local;
import sootup.core.signatures.MethodSignature;
import sootup.spark.PAGEdge.EdgeType;
import sootup.spark.node.AllocationNode;
import sootup.spark.node.InstanceFieldRefNode;
import sootup.spark.node.Node;
import sootup.spark.test.SparkTestUtil;

/** Explanations of why a variable points to an object, and readable points-to sets. */
public class FlowExplainerTest {

  /** The options that change how objects flow */
  enum Mode {
    CHA(SparkOptions.builder().build()),
    ON_THE_FLY(SparkOptions.builder().onFlyCallGraph(true).build()),
    VTA(SparkOptions.vta()),
    BIDIRECTIONAL(
        SparkOptions.builder().onFlyCallGraph(true).simpleEdgesBidirectional(true).build()),
    TYPES_FOR_INVOKE(SparkOptions.builder().onFlyCallGraph(true).typesForInvoke(true).build());

    final SparkOptions options;

    Mode(SparkOptions options) {
      this.options = options;
    }
  }

  @BeforeEach
  public void reset() {
    Engine.resetAllocCount();
  }

  private static MethodSignature main(String className) {
    return SparkTestUtil.idFactory.getMethodSignature(
        SparkTestUtil.idFactory.getClassType(className),
        SparkTestUtil.idFactory.getMainSubSignature());
  }

  /** The solved analysis of the main method of the class */
  private static Spark analyze(String className, SparkOptions options) {
    Spark spark =
        Spark.builder()
            .view(SparkTestUtil.view)
            .entryPoints(List.of(main(className)))
            .sparkOptions(options)
            .build();
    spark.solve();
    return spark;
  }

  private static PointsToAnalysis analyze(String className, boolean onTheFly) {
    return analyze(className, SparkOptions.builder().onFlyCallGraph(onTheFly).build())
        .getPointsToAnalysis();
  }

  /** The local of the main method with the name */
  private static Local local(String className, String name) {
    return SparkTestUtil.view
        .getMethod(main(className))
        .orElseThrow()
        .getBody()
        .getLocals()
        .stream()
        .filter(l -> l.getName().equals(name))
        .findFirst()
        .orElseThrow();
  }

  /** The explanation of the only object that the local of the main method points to */
  private static List<FlowStep> explainOnly(PointsToAnalysis pta, String className, String local) {
    Set<AllocationNode> objects = pta.reachingObjects(local(className, local), main(className));
    assertEquals(1, objects.size());
    return pta.explain(local(className, local), main(className), objects.iterator().next())
        .orElseThrow();
  }

  /** {@code fill(filled)} stores a constant into a field of its parameter, which main reads. */
  @ParameterizedTest(name = "onTheFly={0}")
  @ValueSource(booleans = {false, true})
  public void explainsTheWayThroughAField(boolean onTheFly) {
    List<FlowStep> steps =
        explainOnly(analyze("ConstantStores", onTheFly), "ConstantStores", "fromCallee");
    assertEquals(
        List.of(EdgeType.STORE, EdgeType.LOAD), steps.stream().map(FlowStep::type).toList());
    assertEquals(steps.get(0).base(), steps.get(1).base());
    String store = steps.get(0).toString();
    assertTrue(
        store.startsWith(
            "store: \"callee\" -> target.content in <ConstantStores: void fill(ConstantStores$Box)>,"
                + " a field of new ConstantStores$Box #"),
        store);
    // the compiler reads the field from a copy of the variable
    String load = steps.get(1).toString();
    assertTrue(load.startsWith("load: "), load);
    assertTrue(
        load.contains(
            ".content in <ConstantStores: void main(java.lang.String[])> -> fromCallee"
                + " in <ConstantStores: void main(java.lang.String[])>, a field of new"),
        load);
  }

  /** The text names the variable and its objects. */
  @Test
  public void describesPointsToSets() {
    PointsToAnalysis pta = analyze("ConstantStores", true);
    assertEquals(
        "fromField in <ConstantStores: void main(java.lang.String[])> points to 1 object(s)\n"
            + "  \"field\"",
        pta.describe(local("ConstantStores", "fromField"), main("ConstantStores")));
  }

  /** There is no explanation for an object that the variable does not point to. */
  @Test
  public void nothingToExplain() {
    PointsToAnalysis pta = analyze("ConstantStores", true);
    MethodSignature main = main("ConstantStores");
    AllocationNode other =
        pta.reachingObjects(local("ConstantStores", "box"), main).iterator().next();
    assertEquals(Optional.empty(), pta.explain(local("ConstantStores", "fromField"), main, other));
  }

  /**
   * Everything that the solver finds can be explained: for all test programs, each object of each
   * node has a way that consists of edges of the PAG, whose nodes all point to the object.
   */
  @ParameterizedTest
  @EnumSource(Mode.class)
  public void everyObjectHasAWay(Mode mode) {
    File[] sources = new File("src/test/resources/pta/source").listFiles();
    assertNotNull(sources);
    int explained = 0;
    for (String className :
        Stream.of(sources).map(f -> f.getName().replace(".java", "")).sorted().toList()) {
      if (SparkTestUtil.view.getMethod(main(className)).isEmpty()) {
        continue;
      }
      Spark spark = analyze(className, mode.options);
      PointsToAnalysis pta = spark.getPointsToAnalysis();
      for (Map.Entry<Node, Set<AllocationNode>> e : pta.getPointsToMap().entrySet()) {
        for (AllocationNode object : e.getValue()) {
          List<FlowStep> steps =
              pta.explainNode(e.getKey(), object)
                  .orElseThrow(() -> new AssertionError(className + ": " + object + " at " + e));
          checkWay(spark, steps, object, e.getKey());
          explained++;
        }
      }
    }
    assertTrue(explained > 100, "only " + explained);
  }

  /** Checks the steps with the points-to sets and edges only, independently of the search */
  private static void checkWay(Spark spark, List<FlowStep> steps, AllocationNode object, Node end) {
    var pointsTo = spark.getPointsToAnalysis().getPointsToMap();
    Node current = object;
    AllocationNode inFieldOf = null;
    for (FlowStep step : steps) {
      if (step.type() == EdgeType.LOAD) {
        InstanceFieldRefNode written = (InstanceFieldRefNode) current;
        InstanceFieldRefNode read = (InstanceFieldRefNode) step.source();
        assertEquals(written.getField(), read.getField());
        assertEquals(inFieldOf, step.base());
        assertTrue(pointsTo.get(written.getBase()).contains(step.base()));
        assertTrue(pointsTo.get(read.getBase()).contains(step.base()));
      } else {
        assertEquals(current, step.source());
      }
      assertTrue(
          SparkTestUtil.containsEdge(spark.getPag().getDelegate(), step.source(), step.target()),
          step.toString());
      if (step.type() != EdgeType.STORE) {
        assertTrue(pointsTo.get(step.target()).contains(object), step.toString());
      }
      current = step.target();
      inFieldOf = step.base();
    }
    assertEquals(end, current);
  }
}
