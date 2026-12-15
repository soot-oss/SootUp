package sootup.spark.test.options;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import sootup.callgraph.CallGraph;
import sootup.callgraph.ClassHierarchyAnalysisAlgorithm;
import sootup.callgraph.scope.CallFilter;
import sootup.callgraph.scope.CallResolver;
import sootup.callgraph.scope.ExplorationVerdict;
import sootup.callgraph.scope.VirtualCallResolver;
import sootup.core.signatures.MethodSignature;
import sootup.spark.Engine;
import sootup.spark.Spark;
import sootup.spark.SparkOptions;
import sootup.spark.test.SparkTestUtil;

/**
 * On-the-fly SPARK explores the call graph as the call graph algorithms do: the {@link
 * CallResolver} decides which statements get calls, the {@link VirtualCallResolver} whether a call
 * is added and its target analyzed.
 */
public class OnFlyCallResolverTest {

  private final MethodSignature mainSig =
      SparkTestUtil.idFactory.getMethodSignature(
          SparkTestUtil.idFactory.getClassType("ScopedCalls"),
          SparkTestUtil.idFactory.getMainSubSignature());

  @BeforeEach
  public void reset() {
    Engine.resetAllocCount();
  }

  private MethodSignature library(String name) {
    return SparkTestUtil.idFactory.parseMethodSignature(
        "<ScopedCalls$Library: java.lang.Object " + name + "()>");
  }

  private CallGraph callGraph(CallResolver callResolver, VirtualCallResolver virtualCallResolver) {
    return Spark.builder()
        .view(SparkTestUtil.view)
        .entryPoints(Collections.singletonList(mainSig))
        .sparkOptions(SparkOptions.builder().onFlyCallGraph(true).build())
        .callResolver(callResolver)
        .virtualCallResolver(virtualCallResolver)
        .build()
        .getCallGraph();
  }

  /** Stops the calls to the given method with the given verdict, explores the others */
  private VirtualCallResolver callsTo(String callee, ExplorationVerdict verdict) {
    return (caller, target, stmt) ->
        target.equals(library(callee)) ? verdict : ExplorationVerdict.EXPLORE_METHOD;
  }

  @Test
  public void allCallsAreExploredWithoutRestrictions() {
    CallGraph cg = callGraph(CallResolver.all(), VirtualCallResolver.all());

    assertTrue(cg.callTargetsFrom(library("first")).contains(library("second")));
    assertTrue(cg.callTargetsFrom(library("second")).contains(library("third")));
  }

  @Test
  public void excludedCallsAreNotResolved() {
    CallResolver excludingFirst =
        caller -> caller.getName().equals("first") ? CallFilter.none() : CallFilter.all();
    CallGraph cg = callGraph(excludingFirst, VirtualCallResolver.all());

    assertTrue(cg.containsMethod(library("first")));
    assertFalse(cg.containsMethod(library("second")));
  }

  @Test
  public void targetsOfCallsThatStopAfterTheCallAreNotAnalyzed() {
    CallGraph cg =
        callGraph(CallResolver.all(), callsTo("second", ExplorationVerdict.STOP_AFTER_CALL));

    assertTrue(cg.callTargetsFrom(library("first")).contains(library("second")));
    assertFalse(cg.containsMethod(library("third")));
  }

  @Test
  public void stoppedCallsAreNotInTheCallGraph() {
    CallGraph cg = callGraph(CallResolver.all(), callsTo("second", ExplorationVerdict.STOP));

    assertTrue(cg.containsMethod(library("first")));
    assertFalse(cg.containsMethod(library("second")));
  }

  @Test
  public void exploresAsTheCallGraphAlgorithms() {
    VirtualCallResolver stopAfterSecond = callsTo("second", ExplorationVerdict.STOP_AFTER_CALL);
    CallGraph cha =
        new ClassHierarchyAnalysisAlgorithm(
                SparkTestUtil.view, CallResolver.all(), stopAfterSecond, true)
            .initialize(Collections.singletonList(mainSig));

    assertEquals(
        cha.getMethodSignatures(),
        callGraph(CallResolver.all(), stopAfterSecond).getMethodSignatures());
  }
}
