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
import sootup.core.jimple.Jimple;
import sootup.core.jimple.common.Local;
import sootup.core.jimple.common.constant.ClassConstant;
import sootup.core.jimple.common.stmt.JAssignStmt;
import sootup.core.model.SourceType;
import sootup.core.signatures.MethodSignature;
import sootup.core.types.ClassType;
import sootup.core.types.Type;
import sootup.java.bytecode.frontend.inputlocation.JavaClassPathAnalysisInputLocation;
import sootup.java.core.views.JavaView;
import sootup.spark.Engine;
import sootup.spark.Spark;
import sootup.spark.SparkOptions;
import sootup.spark.node.AllocationNode;
import sootup.spark.test.SparkTestUtil;

/**
 * With {@code typesForInvoke}, on-the-fly Spark resolves reflective calls with the objects that
 * reach them, like Soot's {@code types-for-invoke}.
 */
public class TypesForInvokeTest {

  private final ClassType mainType = SparkTestUtil.idFactory.getClassType("ReflectiveCalls");
  private final ClassType receiverType =
      SparkTestUtil.idFactory.getClassType("ReflectiveCalls$Receiver");
  private final ClassType createdType =
      SparkTestUtil.idFactory.getClassType("ReflectiveCalls$Created");
  private final ClassType objectType = SparkTestUtil.idFactory.getClassType("java.lang.Object");
  private final MethodSignature mainSig =
      SparkTestUtil.idFactory.getMethodSignature(
          mainType, SparkTestUtil.idFactory.getMainSubSignature());

  @BeforeEach
  public void reset() {
    Engine.resetAllocCount();
  }

  private Spark spark(boolean typesForInvoke) {
    return Spark.builder()
        .view(SparkTestUtil.view)
        .entryPoints(Collections.singletonList(mainSig))
        .sparkOptions(
            SparkOptions.builder().onFlyCallGraph(true).typesForInvoke(typesForInvoke).build())
        .build();
  }

  private MethodSignature receiverMethod(String subSignature) {
    return SparkTestUtil.idFactory.parseMethodSignature(
        "<ReflectiveCalls$Receiver: " + subSignature + ">");
  }

  private MethodSignature constructor(ClassType type) {
    return SparkTestUtil.idFactory.getMethodSignature(
        type, "<init>", "void", Collections.emptyList());
  }

  private Set<MethodSignature> targetsFromMain(CallGraph cg) {
    return cg.callsFrom(mainSig).stream()
        .map(CallGraph.Call::targetMethodSignature)
        .collect(Collectors.toSet());
  }

  private Set<Type> reachingTypes(Spark spark, String local) {
    return spark
        .getPointsToAnalysis()
        .reachingObjects(Jimple.newLocal(local, objectType), mainSig)
        .stream()
        .map(AllocationNode::getType)
        .collect(Collectors.toSet());
  }

  @Test
  public void methodInvokeCallsTheFittingMethodsOfTheReceiverType() {
    Set<MethodSignature> targets = targetsFromMain(spark(true).getCallGraph());

    assertTrue(targets.contains(receiverMethod("java.lang.Object echo(java.lang.Object)")));
    assertFalse(
        targets.contains(receiverMethod("void noArguments()")),
        "the argument array has one element");
    assertFalse(
        targets.contains(
            receiverMethod("java.lang.Object twoArguments(java.lang.Object,java.lang.Object)")),
        "the argument array has one element");
    assertFalse(
        targets.contains(receiverMethod("int primitive(int)")),
        "an Object cannot be unboxed to an int");
  }

  @Test
  public void methodInvokeCallsTheMethodsThatVirtualDispatchSelects() {
    Set<MethodSignature> targets = targetsFromMain(spark(true).getCallGraph());

    assertTrue(
        targets.contains(
            SparkTestUtil.idFactory.parseMethodSignature(
                "<ReflectiveCalls$Greeting: java.lang.Object greet(java.lang.Object)>")),
        "the receiver inherits the default method");
    assertFalse(
        targets.contains(
            SparkTestUtil.idFactory.parseMethodSignature(
                "<ReflectiveCalls$Base: java.lang.Object echo(java.lang.Object)>")),
        "the receiver overrides the method of its superclass");
  }

  @Test
  public void staticTypesOfStoredArgumentsSelectTheMethodsWithoutPointsToInformation() {
    // the argument comes from the parameter of main, so no object reaches the argument array
    MethodSignature storedMain =
        SparkTestUtil.idFactory.getMethodSignature(
            SparkTestUtil.idFactory.getClassType("ReflectiveStoredTypes"),
            SparkTestUtil.idFactory.getMainSubSignature());
    Spark spark =
        Spark.builder()
            .view(SparkTestUtil.view)
            .entryPoints(Collections.singletonList(storedMain))
            .sparkOptions(SparkOptions.builder().onFlyCallGraph(true).typesForInvoke(true).build())
            .build();
    Set<MethodSignature> targets =
        spark.getCallGraph().callsFrom(storedMain).stream()
            .map(CallGraph.Call::targetMethodSignature)
            .collect(Collectors.toSet());

    assertTrue(
        targets.contains(
            SparkTestUtil.idFactory.parseMethodSignature(
                "<ReflectiveStoredTypes$Target: void takesString(java.lang.String)>")));
    assertFalse(
        targets.contains(
            SparkTestUtil.idFactory.parseMethodSignature(
                "<ReflectiveStoredTypes$Target: void takesInteger(java.lang.Integer)>")),
        "a String is stored in the argument array");
    assertFalse(
        targets.contains(
            SparkTestUtil.idFactory.parseMethodSignature(
                "<ReflectiveStoredTypes$Target: void takesList(java.util.List)>")),
        "a String is stored in the argument array");
  }

  @Test
  public void argumentsAndReturnValueFlowThroughMethodInvoke() {
    // l3 = m.invoke(l1, {l2}) where echo returns its argument
    assertEquals(Set.of(objectType), reachingTypes(spark(true), "l3"));
  }

  @Test
  public void argumentsFlowByPositionWhenTheCallerFillsTheArray() {
    ClassType positions = SparkTestUtil.idFactory.getClassType("ReflectiveArgumentPositions");
    MethodSignature main =
        SparkTestUtil.idFactory.getMethodSignature(
            positions, SparkTestUtil.idFactory.getMainSubSignature());
    Spark spark =
        Spark.builder()
            .view(SparkTestUtil.view)
            .entryPoints(Collections.singletonList(main))
            .sparkOptions(SparkOptions.builder().onFlyCallGraph(true).typesForInvoke(true).build())
            .build();
    Type first = SparkTestUtil.idFactory.getClassType("ReflectiveArgumentPositions$First");
    Type second = SparkTestUtil.idFactory.getClassType("ReflectiveArgumentPositions$Second");

    // pair(first, second) as javac's varargs array: by position
    assertEquals(Set.of(first), parameterTypes(spark, "pair", 0));
    assertEquals(Set.of(second), parameterTypes(spark, "pair", 1));
    // the array of other(...) is passed to keep(...) first: every element to every parameter
    assertEquals(Set.of(first, second), parameterTypes(spark, "other", 0));
    assertEquals(Set.of(first, second), parameterTypes(spark, "other", 2));
  }

  private Set<Type> parameterTypes(Spark spark, String method, int index) {
    MethodSignature target =
        SparkTestUtil.idFactory.parseMethodSignature(
            "<ReflectiveArgumentPositions$Target: java.lang.Object "
                + method
                + (method.equals("pair")
                    ? "(java.lang.Object,java.lang.Object)>"
                    : "(java.lang.Object,java.lang.Object,java.lang.Object)>"));
    Local parameter =
        SparkTestUtil.view.getMethod(target).orElseThrow().getBody().getParameterLocal(index);
    return spark.getPointsToAnalysis().reachingObjects(parameter, target).stream()
        .map(AllocationNode::getType)
        .collect(Collectors.toSet());
  }

  @Test
  public void newInstanceInstantiatesTheClassOfForName() {
    Spark spark = spark(true);

    assertEquals(Set.of(createdType), reachingTypes(spark, "l4"));
    assertTrue(targetsFromMain(spark.getCallGraph()).contains(constructor(createdType)));
  }

  @Test
  public void newInstanceInstantiatesTheClassOfGetClass() {
    Spark spark = spark(true);

    assertEquals(Set.of(receiverType), reachingTypes(spark, "l5"));
  }

  @Test
  public void reflectiveCallsInLibraryClassesAreNotResolved() {
    JavaView libraryView =
        new JavaView(
            new JavaClassPathAnalysisInputLocation(
                "src/test/resources/pta/binary", SourceType.Library, Collections.emptyList()));
    Spark spark =
        Spark.builder()
            .view(libraryView)
            .entryPoints(Collections.singletonList(mainSig))
            .sparkOptions(SparkOptions.builder().onFlyCallGraph(true).typesForInvoke(true).build())
            .build();
    Set<MethodSignature> targets = targetsFromMain(spark.getCallGraph());

    assertFalse(targets.contains(receiverMethod("java.lang.Object echo(java.lang.Object)")));
    assertFalse(targets.contains(constructor(createdType)));
  }

  @Test
  public void classObjectsAreOnlyTrackedOnTheFly() {
    Local classLocal =
        SparkTestUtil.view.getMethod(mainSig).get().getBody().getStmts().stream()
            .filter(
                stmt ->
                    stmt instanceof JAssignStmt assign
                        && assign.getRightOp() instanceof ClassConstant)
            .map(stmt -> (Local) ((JAssignStmt) stmt).getLeftOp())
            .findFirst()
            .orElseThrow();
    Spark withCallGraph =
        Spark.builder()
            .view(SparkTestUtil.view)
            .entryPoints(Collections.singletonList(mainSig))
            .sparkOptions(SparkOptions.builder().typesForInvoke(true).build())
            .build();

    assertEquals(
        Set.of(SparkTestUtil.idFactory.getClassType("java.lang.Class")),
        spark(true).getPointsToAnalysis().reachingObjects(classLocal, mainSig).stream()
            .map(AllocationNode::getType)
            .collect(Collectors.toSet()));
    assertTrue(
        withCallGraph.getPointsToAnalysis().reachingObjects(classLocal, mainSig).isEmpty(),
        "without onFlyCallGraph, no reflective call uses the Class objects");
  }

  @Test
  public void reflectiveCallsAreNotResolvedByDefault() {
    Spark spark = spark(false);
    Set<MethodSignature> targets = targetsFromMain(spark.getCallGraph());

    assertFalse(targets.contains(receiverMethod("java.lang.Object echo(java.lang.Object)")));
    assertFalse(targets.contains(constructor(createdType)));
    assertTrue(reachingTypes(spark, "l4").isEmpty());
  }
}
