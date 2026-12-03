package sootup.spark.test;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import sootup.core.jimple.common.Local;
import sootup.core.jimple.common.expr.JCastExpr;
import sootup.core.jimple.common.stmt.JAssignStmt;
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
 * or an {@code OtherJob}.
 */
public class TypeFilteringTest {

  private final MethodSignature mainSig =
      SparkTestUtil.idFactory.getMethodSignature(
          SparkTestUtil.idFactory.getClassType("DeclaredTypeDispatch"),
          SparkTestUtil.idFactory.getMainSubSignature());

  private PointsToAnalysis pointsTo(boolean onFly, boolean ignoreTypes) {
    Engine.resetAllocCount();
    return Spark.builder()
        .view(SparkTestUtil.view)
        .entryPoints(List.of(mainSig))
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

  private Set<Type> typesOf(PointsToAnalysis pta, Local local) {
    return pta.reachingObjects(local, mainSig).stream()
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
}
