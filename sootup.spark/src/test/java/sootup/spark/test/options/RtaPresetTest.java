package sootup.spark.test.options;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import sootup.callgraph.CallGraph;
import sootup.callgraph.CallGraphConfig;
import sootup.core.jimple.common.Local;
import sootup.core.jimple.common.stmt.JAssignStmt;
import sootup.core.signatures.FieldSignature;
import sootup.core.signatures.MethodSignature;
import sootup.core.types.PrimitiveType;
import sootup.core.types.Type;
import sootup.spark.Engine;
import sootup.spark.PointsToAnalysis;
import sootup.spark.Spark;
import sootup.spark.SparkCallGraphConfig;
import sootup.spark.SparkOptions;
import sootup.spark.node.VariableNode;
import sootup.spark.test.SparkTestUtil;

public class RtaPresetTest {

  private final MethodSignature mainSig =
      SparkTestUtil.idFactory.getMethodSignature(
          SparkTestUtil.idFactory.getClassType("RtaPreset"),
          SparkTestUtil.idFactory.getMainSubSignature());

  @BeforeEach
  public void reset() {
    Engine.resetAllocCount();
  }

  private Spark spark(SparkOptions options) {
    return Spark.builder()
        .view(SparkTestUtil.view)
        .entryPoints(List.of(mainSig))
        .sparkOptions(options)
        .build();
  }

  /** The classes whose area() the call in main reaches */
  private Set<String> areaTargets(CallGraph callGraph) {
    return callGraph.callTargetsFrom(mainSig).stream()
        .filter(m -> m.getName().equals("area"))
        .map(m -> m.getDeclClassType().getClassName())
        .collect(Collectors.toSet());
  }

  private List<Local> assignedLocals() {
    return SparkTestUtil.view.getMethod(mainSig).orElseThrow().getBody().getStmts().stream()
        .filter(JAssignStmt.class::isInstance)
        .map(stmt -> ((JAssignStmt) stmt).getLeftOp())
        .filter(Local.class::isInstance)
        .map(Local.class::cast)
        .toList();
  }

  @Test
  public void presetSetsTheOptionsOfRta() {
    SparkOptions rta = SparkOptions.rta();
    assertTrue(rta.isRta());
    assertTrue(rta.isTypesForSites());
    assertFalse(rta.isOnFlyCallGraph());
    assertFalse(SparkOptions.defaultOptions().isRta());
  }

  @Test
  public void virtualCallsReachAllInstantiatedSubtypes() {
    // neither Triangle nor InheritsArea is created; Unrelated inherits Base.area(), but is no Shape
    Set<String> instantiated = Set.of("RtaPreset$Circle", "RtaPreset$Square");
    assertEquals(instantiated, areaTargets(spark(SparkOptions.rta()).getCallGraph()));
    // the same with one object per allocation site, or in field-based mode
    assertEquals(
        instantiated, areaTargets(spark(SparkOptions.builder().rta(true).build()).getCallGraph()));
    assertEquals(
        instantiated,
        areaTargets(
            spark(
                    SparkOptions.builder()
                        .rta(true)
                        .ignoreBaseObjects(true)
                        .simplifySccs(true)
                        .simpleEdgesBidirectional(true)
                        .build())
                .getCallGraph()));
    assertEquals(
        Set.of("RtaPreset$Circle"),
        areaTargets(spark(SparkOptions.defaultOptions()).getCallGraph()));
    assertEquals(Set.of("RtaPreset$Circle"), areaTargets(spark(SparkOptions.vta()).getCallGraph()));
  }

  @Test
  public void configurableViaCallGraphConfig() {
    CallGraph callGraph =
        CallGraphConfig.builder()
            .view(SparkTestUtil.view)
            .entryPoints(List.of(mainSig))
            .into(SparkCallGraphConfig::from)
            .sparkOptions(SparkOptions.rta())
            .build()
            .computeCallGraph();
    assertEquals(Set.of("RtaPreset$Circle", "RtaPreset$Square"), areaTargets(callGraph));
  }

  @Test
  public void lambdaBodiesAreReached() {
    CallGraph callGraph = spark(SparkOptions.rta()).getCallGraph();
    assertTrue(
        callGraph.getMethodSignatures().stream().anyMatch(m -> m.getName().equals("lambdaTarget")));
  }

  @Test
  public void allVariablesShareOnePointsToSet() {
    Spark spark = spark(SparkOptions.rta());
    PointsToAnalysis pta = spark.getPointsToAnalysis();
    long variables =
        pta.getPointsToMap().keySet().stream().filter(VariableNode.class::isInstance).count();
    assertEquals(1, variables);

    FieldSignature sink =
        SparkTestUtil.idFactory.getFieldSignature(
            "sink",
            mainSig.getDeclClassType(),
            SparkTestUtil.idFactory.getClassType("java.lang.Object"));
    Set<Type> all =
        pta.reachingObjects(Set.of(), sink).stream()
            .map(o -> o.getType())
            .collect(Collectors.toSet());
    for (String type :
        List.of(
            "RtaPreset$Circle", "RtaPreset$Square", "RtaPreset$Unrelated", "RtaPreset$Cell[]")) {
      // also the inner array of new Cell[1][1]
      assertTrue(all.contains(SparkTestUtil.idFactory.getType(type)), type);
    }
    for (Local local : assignedLocals()) {
      Set<Type> expected = local.getType() instanceof PrimitiveType ? Set.of() : all;
      assertEquals(expected, pta.reachingTypes(local, mainSig), local.toString());
    }
    assertTrue(assignedLocals().stream().anyMatch(l -> l.getType() instanceof PrimitiveType));
  }

  @Test
  public void incompatibleWithOnFlyCallGraph() {
    SparkOptions options = SparkOptions.builder().rta(true).onFlyCallGraph(true).build();
    assertThrows(IllegalArgumentException.class, () -> spark(options));
  }
}
