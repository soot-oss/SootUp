package sootup.spark.test;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import sootup.core.jimple.common.Local;
import sootup.core.jimple.common.expr.JCastExpr;
import sootup.core.jimple.common.stmt.JAssignStmt;
import sootup.core.jimple.common.stmt.JReturnStmt;
import sootup.core.signatures.MethodSignature;
import sootup.core.types.Type;
import sootup.spark.Engine;
import sootup.spark.PointsToAnalysis;
import sootup.spark.Spark;
import sootup.spark.SparkOptions;
import sootup.spark.node.AllocationNode;

/**
 * Points-to sets hold only objects that a node's declared type can hold, unless types are ignored.
 * In {@code DeclaredTypeDispatch}, {@code job = (MyJob) o} where {@code o} may hold a {@code MyJob}
 * or an {@code OtherJob}. In {@code ArrayElementTypes}, an {@code A} and a {@code B} are stored
 * through a view of an {@code A[]} or a {@code B[]}.
 */
public class TypeFilteringTest {

  private final MethodSignature mainSig =
      SparkTestUtil.idFactory.getMethodSignature(
          SparkTestUtil.idFactory.getClassType("DeclaredTypeDispatch"),
          SparkTestUtil.idFactory.getMainSubSignature());

  private final MethodSignature arrayMainSig =
      SparkTestUtil.idFactory.getMethodSignature(
          SparkTestUtil.idFactory.getClassType("ArrayElementTypes"),
          SparkTestUtil.idFactory.getMainSubSignature());

  private final MethodSignature firstSig =
      SparkTestUtil.idFactory.getMethodSignature(
          "ArrayElementTypes", "first", "java.lang.Object", List.of("java.lang.Object[]"));

  private PointsToAnalysis pointsTo(boolean onFly, boolean ignoreTypes) {
    return pointsTo(mainSig, onFly, ignoreTypes);
  }

  private PointsToAnalysis pointsTo(MethodSignature entry, boolean onFly, boolean ignoreTypes) {
    Engine.resetAllocCount();
    return Spark.builder()
        .view(SparkTestUtil.view)
        .entryPoints(List.of(entry))
        .sparkOptions(SparkOptions.builder().onFlyCallGraph(onFly).ignoreTypes(ignoreTypes).build())
        .build()
        .getPointsToAnalysis();
  }

  /** The local that the cast assigns */
  private Local castLocal() {
    return SparkTestUtil.view.getMethod(mainSig).get().getBody().getStmts().stream()
        .filter(s -> s instanceof JAssignStmt assign && assign.getRightOp() instanceof JCastExpr)
        .map(s -> (Local) ((JAssignStmt) s).getLeftOp())
        .findFirst()
        .get();
  }

  /** The local that {@code first} returns, an element of the A[] */
  private Local firstElement() {
    return SparkTestUtil.view.getMethod(firstSig).get().getBody().getStmts().stream()
        .filter(s -> s instanceof JReturnStmt)
        .map(s -> (Local) ((JReturnStmt) s).getOp())
        .findFirst()
        .get();
  }

  private Set<Type> typesOf(PointsToAnalysis pta, Local local) {
    return typesOf(pta, local, mainSig);
  }

  private Set<Type> typesOf(PointsToAnalysis pta, Local local, MethodSignature method) {
    return pta.reachingObjects(local, method).stream()
        .map(AllocationNode::getType)
        .collect(Collectors.toSet());
  }

  private Type type(String job) {
    return SparkTestUtil.idFactory.getClassType("DeclaredTypeDispatch$" + job);
  }

  @Test
  public void castLocalHoldsOnlyTheObjectsOfItsType() {
    for (boolean onFly : new boolean[] {true, false}) {
      assertEquals(
          Set.of(type("MyJob")), typesOf(pointsTo(onFly, false), castLocal()), "onFly=" + onFly);
      assertEquals(
          Set.of(type("MyJob"), type("OtherJob")),
          typesOf(pointsTo(onFly, true), castLocal()),
          "onFly=" + onFly + ", ignoring types");
    }
  }

  @Test
  public void arrayElementsHoldOnlyTheObjectsOfTheElementType() {
    Type a = SparkTestUtil.idFactory.getClassType("ArrayElementTypes$A");
    Type b = SparkTestUtil.idFactory.getClassType("ArrayElementTypes$B");
    for (boolean onFly : new boolean[] {true, false}) {
      assertEquals(
          Set.of(a),
          typesOf(pointsTo(arrayMainSig, onFly, false), firstElement(), firstSig),
          "onFly=" + onFly);
      assertEquals(
          Set.of(a, b),
          typesOf(pointsTo(arrayMainSig, onFly, true), firstElement(), firstSig),
          "onFly=" + onFly + ", ignoring types");
    }
  }
}
