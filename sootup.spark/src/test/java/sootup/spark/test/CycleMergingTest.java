package sootup.spark.test;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import sootup.core.signatures.MethodSignature;
import sootup.core.types.ClassType;
import sootup.spark.Engine;
import sootup.spark.PointsToAnalysis;
import sootup.spark.Spark;
import sootup.spark.SparkOptions;
import sootup.spark.node.AllocationNode;
import sootup.spark.node.VariableNode;

/** Variables that are assigned to each other in a cycle are merged, as in Soot's simplify-sccs. */
public class CycleMergingTest {

  private final MethodSignature mainSig =
      SparkTestUtil.idFactory.getMethodSignature(
          SparkTestUtil.idFactory.getClassType("SimplifySccs"),
          SparkTestUtil.idFactory.getMainSubSignature());

  @BeforeEach
  public void reset() {
    Engine.resetAllocCount();
  }

  private PointsToAnalysis pointsTo(SparkOptions options) {
    Engine.resetAllocCount();
    return Spark.builder()
        .view(SparkTestUtil.view)
        .entryPoints(List.of(mainSig))
        .sparkOptions(options)
        .build()
        .getPointsToAnalysis();
  }

  /** The points-to sets of the variables of main that hold an object of the given class */
  private List<Set<AllocationNode>> setsOfMainWith(PointsToAnalysis pta, String className) {
    ClassType type = SparkTestUtil.idFactory.getClassType(className);
    return pta.getPointsToMap().entrySet().stream()
        .filter(
            e ->
                e.getKey() instanceof VariableNode
                    && e.getKey().getContainingMethodSig().getName().equals("main"))
        .map(Map.Entry::getValue)
        .filter(pts -> pts.stream().anyMatch(object -> object.getType().equals(type)))
        .toList();
  }

  /** Distinct in the sense of ==, not of equals */
  private static int distinctInstances(List<Set<AllocationNode>> sets) {
    Set<Set<AllocationNode>> instances = Collections.newSetFromMap(new IdentityHashMap<>());
    instances.addAll(sets);
    return instances.size();
  }

  @Test
  public void variablesOfACycleShareOneSet() {
    // a, b and t are assigned to each other in a loop
    List<Set<AllocationNode>> sets =
        setsOfMainWith(pointsTo(SparkOptions.defaultOptions()), "SimplifySccs$B");
    assertTrue(distinctInstances(sets) < sets.size());
  }
}
