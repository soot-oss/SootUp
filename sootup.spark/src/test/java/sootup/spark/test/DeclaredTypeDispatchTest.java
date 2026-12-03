package sootup.spark.test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import sootup.callgraph.CallGraph;
import sootup.core.signatures.MethodSignature;
import sootup.spark.Engine;
import sootup.spark.Spark;
import sootup.spark.SparkOptions;

/**
 * A receiver that the call's local cannot hold is not dispatched to: SPARK's points-to sets are not
 * filtered by type, so the local of a cast also points to the objects that the cast rejects.
 */
public class DeclaredTypeDispatchTest {

  private final MethodSignature mainSig =
      SparkTestUtil.idFactory.getMethodSignature(
          SparkTestUtil.idFactory.getClassType("DeclaredTypeDispatch"),
          SparkTestUtil.idFactory.getMainSubSignature());

  private static MethodSignature go(String job) {
    return SparkTestUtil.idFactory.parseMethodSignature(
        "<DeclaredTypeDispatch$" + job + ": void go()>");
  }

  @Test
  public void receiversThatTheLocalCannotHoldAreNotDispatchedTo() {
    // job = (MyJob) o, where o may also be an OtherJob; the call of go() names Job
    for (boolean onFly : new boolean[] {true, false}) {
      Engine.resetAllocCount();
      CallGraph cg =
          Spark.builder()
              .view(SparkTestUtil.view)
              .entryPoints(List.of(mainSig))
              .sparkOptions(SparkOptions.builder().onFlyCallGraph(onFly).build())
              .build()
              .getCallGraph();
      Set<MethodSignature> targets =
          cg.callsFrom(mainSig).stream()
              .map(CallGraph.Call::targetMethodSignature)
              .collect(Collectors.toSet());
      assertTrue(targets.contains(go("MyJob")), "onFly=" + onFly);
      assertFalse(targets.contains(go("OtherJob")), "onFly=" + onFly);
    }
  }
}
