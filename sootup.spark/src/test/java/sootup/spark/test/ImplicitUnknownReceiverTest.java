package sootup.spark.test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import sootup.callgraph.CallGraph;
import sootup.callgraph.implicit.ImplicitCall;
import sootup.callgraph.implicit.ImplicitCallModel;
import sootup.callgraph.implicit.ImplicitCallTarget;
import sootup.core.signatures.MethodSignature;
import sootup.spark.Engine;
import sootup.spark.Spark;
import sootup.spark.SparkOptions;

/**
 * On-the-fly SPARK decides an implicit call by the targets that the points-to sets give its call. A
 * call whose receiver no analyzed code allocates still has none when points-to reaches a fixpoint;
 * it is then decided by the method it resolves to. A receiver that is allocated in another method
 * is not mistaken for an unknown one.
 */
public class ImplicitUnknownReceiverTest {

  private static final String FLOW = "ImplicitUnknownReceiver";

  private final MethodSignature mainSig =
      SparkTestUtil.idFactory.getMethodSignature(
          SparkTestUtil.idFactory.getClassType(FLOW),
          SparkTestUtil.idFactory.getMainSubSignature());

  @BeforeEach
  public void reset() {
    Engine.resetAllocCount();
  }

  private static MethodSignature sig(String signature) {
    return SparkTestUtil.idFactory.parseMethodSignature(signature);
  }

  /** Pool.submit(Job) calls work() on the job */
  private static ImplicitCallModel model() {
    return ImplicitCallModel.of(
        List.of(
            new ImplicitCall(
                sig("<" + FLOW + "$Pool: void submit(" + FLOW + "$Job)>"),
                false,
                List.of(
                    new ImplicitCallTarget.Direct(
                        0, SparkTestUtil.idFactory.parseMethodSubSignature("void work()"))))));
  }

  private CallGraph callGraph() {
    return callGraph(true, model());
  }

  private CallGraph callGraph(boolean onFly, ImplicitCallModel model) {
    Engine.resetAllocCount();
    return Spark.builder()
        .view(SparkTestUtil.view)
        .entryPoints(List.of(mainSig))
        .sparkOptions(SparkOptions.builder().onFlyCallGraph(onFly).build())
        .implicitCallModel(model)
        .build()
        .getCallGraph();
  }

  private static Set<MethodSignature> targets(CallGraph cg, MethodSignature source) {
    return cg.callsFrom(source).stream()
        .map(CallGraph.Call::targetMethodSignature)
        .collect(Collectors.toSet());
  }

  @Test
  public void callOnAReceiverWithoutAllocationsIsDecidedByItsResolvedMethod() {
    // the pool comes from native code; the call resolves to Pool.submit(Job), the source
    assertTrue(targets(callGraph(), mainSig).contains(sig("<" + FLOW + "$Unknown: void work()>")));
  }

  @Test
  public void receiverAllocatedInAnotherMethodIsNotUnknown() {
    // the DroppingPool reaches submitTo() through its parameter, after the first round
    MethodSignature submitTo = sig("<" + FLOW + ": void submitTo(" + FLOW + "$Pool)>");
    Set<MethodSignature> targets = targets(callGraph(), submitTo);
    assertTrue(targets.contains(sig("<" + FLOW + "$DroppingPool: void submit(" + FLOW + "$Job)>")));
    assertFalse(targets.contains(sig("<" + FLOW + "$Dropped: void work()>")));
  }

  @Test
  public void returnedObjectGivesTheReceiverOfLaterCalls() {
    // a rule says that nativePool() returns a Pool, which the analysis does not see created
    ImplicitCallModel model =
        ImplicitCallModel.of(
            List.of(
                new ImplicitCall(
                    sig("<" + FLOW + ": " + FLOW + "$Pool nativePool()>"),
                    true,
                    List.of(new ImplicitCallTarget.Returned(null)))));
    MethodSignature submit = sig("<" + FLOW + "$Pool: void submit(" + FLOW + "$Job)>");
    for (boolean onFly : new boolean[] {true, false}) {
      CallGraph without = callGraph(onFly, model());
      CallGraph with = callGraph(onFly, model);
      // without the object, no receiver of nativePool().submit(...) is known
      assertFalse(targets(without, mainSig).contains(submit), "onFly=" + onFly);
      assertTrue(targets(with, mainSig).contains(submit), "onFly=" + onFly);
    }
  }
}
