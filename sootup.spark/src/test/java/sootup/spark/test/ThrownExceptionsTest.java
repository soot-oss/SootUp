package sootup.spark.test;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Collections;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import sootup.core.jimple.common.Local;
import sootup.core.jimple.common.ref.JCaughtExceptionRef;
import sootup.core.jimple.common.stmt.JIdentityStmt;
import sootup.core.signatures.MethodSignature;
import sootup.core.types.Type;
import sootup.spark.Engine;
import sootup.spark.PointsToAnalysis;
import sootup.spark.Spark;
import sootup.spark.SparkOptions;
import sootup.spark.node.AllocationNode;

/** Thrown exceptions reach the handlers that catch them. */
public class ThrownExceptionsTest {

  private final MethodSignature mainSig =
      SparkTestUtil.idFactory.getMethodSignature(
          SparkTestUtil.idFactory.getClassType("ThrownExceptions"),
          SparkTestUtil.idFactory.getMainSubSignature());

  @BeforeEach
  public void reset() {
    Engine.resetAllocCount();
  }

  private Local caughtException() {
    return SparkTestUtil.view.getMethod(mainSig).get().getBody().getStmts().stream()
        .filter(s -> s instanceof JIdentityStmt)
        .map(s -> (JIdentityStmt) s)
        .filter(s -> s.getRightOp() instanceof JCaughtExceptionRef)
        .map(JIdentityStmt::getLeftOp)
        .findFirst()
        .get();
  }

  private Set<Type> caughtTypes(boolean onTheFly) {
    PointsToAnalysis pta =
        Spark.builder()
            .view(SparkTestUtil.view)
            .entryPoints(Collections.singletonList(mainSig))
            .sparkOptions(SparkOptions.builder().onFlyCallGraph(onTheFly).build())
            .build()
            .getPointsToAnalysis();
    return pta.reachingObjects(caughtException(), mainSig).stream()
        .map(AllocationNode::getType)
        .collect(Collectors.toSet());
  }

  @Test
  public void thrownExceptionReachesHandler() {
    assertEquals(
        Set.of(SparkTestUtil.idFactory.getClassType("java.lang.IllegalStateException")),
        caughtTypes(false));
  }

  @Test
  public void thrownExceptionReachesHandlerOnTheFly() {
    assertEquals(
        Set.of(SparkTestUtil.idFactory.getClassType("java.lang.IllegalStateException")),
        caughtTypes(true));
  }
}
