package sootup.spark.test.options;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import sootup.callgraph.CallGraph;
import sootup.callgraph.ClassHierarchyAnalysisAlgorithm;
import sootup.callgraph.scope.SuppressClinitCallResolver;
import sootup.core.jimple.Jimple;
import sootup.core.signatures.MethodSignature;
import sootup.core.types.ClassType;
import sootup.spark.Engine;
import sootup.spark.PointsToAnalysis;
import sootup.spark.Spark;
import sootup.spark.SparkOptions;
import sootup.spark.node.AllocationNode;
import sootup.spark.test.SparkTestUtil;

/**
 * In on-the-fly mode, Spark models the static initializers that the reachable statements trigger:
 * reading or writing a static field, calling a static method and instantiating a class trigger the
 * {@code <clinit>} of the class and of its superclasses.
 */
public class OnFlyClinitTest {

  private final ClassType mainType = SparkTestUtil.idFactory.getClassType("ClinitAllocation");
  private final MethodSignature mainSig =
      SparkTestUtil.idFactory.getMethodSignature(
          mainType, SparkTestUtil.idFactory.getMainSubSignature());

  @BeforeEach
  public void reset() {
    Engine.resetAllocCount();
  }

  private Spark spark() {
    return Spark.builder()
        .view(SparkTestUtil.view)
        .entryPoints(Collections.singletonList(mainSig))
        .sparkOptions(SparkOptions.builder().onFlyCallGraph(true).build())
        .build();
  }

  /** As the NONE configuration of the call graph algorithms: no static initializer is called */
  private Spark sparkWithoutStaticInitializers() {
    return Spark.builder()
        .view(SparkTestUtil.view)
        .entryPoints(Collections.singletonList(mainSig))
        .sparkOptions(SparkOptions.builder().onFlyCallGraph(true).build())
        .virtualCallResolver(new SuppressClinitCallResolver(SparkTestUtil.view))
        .seedEntryPointClinits(false)
        .build();
  }

  private MethodSignature clinit(String className) {
    return SparkTestUtil.idFactory.getStaticInitializerSignature(
        SparkTestUtil.idFactory.getClassType(className));
  }

  private Set<MethodSignature> clinitCallsFromMain(CallGraph cg) {
    return cg.callsFrom(mainSig).stream()
        .map(CallGraph.Call::targetMethodSignature)
        .filter(sig -> sig.getName().equals("<clinit>"))
        .collect(Collectors.toSet());
  }

  @Test
  public void staticInitializersOfTriggeredClassesAreReachable() {
    CallGraph cg = spark().getCallGraph();

    assertEquals(
        Set.of(
            clinit("ClinitAllocation$Holder"),
            clinit("ClinitAllocation$Child"),
            clinit("ClinitAllocation$Parent"),
            clinit("ClinitAllocation$Factory")),
        clinitCallsFromMain(cg),
        "static field read, instantiation (incl. superclass) and static call trigger <clinit>");
  }

  @Test
  public void staticInitializerCallsAreTheOnesOfTheCallGraphAlgorithms() {
    CallGraph cha =
        new ClassHierarchyAnalysisAlgorithm(SparkTestUtil.view)
            .initialize(Collections.singletonList(mainSig));

    assertEquals(clinitCallsFromMain(cha), clinitCallsFromMain(spark().getCallGraph()));
  }

  @Test
  public void objectsAllocatedInStaticInitializersReachTheirReaders() {
    PointsToAnalysis pta = spark().getPointsToAnalysis();
    ClassType objectType = SparkTestUtil.idFactory.getClassType("java.lang.Object");

    Set<AllocationNode> fromField = pta.reachingObjects(Jimple.newLocal("l1", objectType), mainSig);
    assertEquals(1, fromField.size(), fromField.toString());
    assertEquals(
        clinit("ClinitAllocation$Holder"),
        fromField.iterator().next().getContainingMethodSig(),
        "the object read from Holder.obj is allocated in Holder.<clinit>");

    Set<AllocationNode> fromCall = pta.reachingObjects(Jimple.newLocal("l3", objectType), mainSig);
    assertEquals(1, fromCall.size(), fromCall.toString());
    assertEquals(
        clinit("ClinitAllocation$Factory"),
        fromCall.iterator().next().getContainingMethodSig(),
        "the object returned by Factory.create() is allocated in Factory.<clinit>");
  }

  @Test
  public void staticInitializersCanBeLeftUnmodeled() {
    Spark spark = sparkWithoutStaticInitializers();

    assertTrue(clinitCallsFromMain(spark.getCallGraph()).isEmpty());
    assertFalse(spark.getCallGraph().containsMethod(clinit("ClinitAllocation$Holder")));
    assertTrue(
        spark
            .getPointsToAnalysis()
            .reachingObjects(
                Jimple.newLocal("l1", SparkTestUtil.idFactory.getClassType("java.lang.Object")),
                mainSig)
            .isEmpty());
  }
}
