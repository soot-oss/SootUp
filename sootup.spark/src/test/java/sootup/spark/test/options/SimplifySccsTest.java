package sootup.spark.test.options;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import sootup.core.signatures.MethodSignature;
import sootup.core.types.ClassType;
import sootup.core.types.Type;
import sootup.spark.Engine;
import sootup.spark.PointsToAnalysis;
import sootup.spark.Spark;
import sootup.spark.SparkOptions;
import sootup.spark.node.AllocationNode;
import sootup.spark.node.Node;
import sootup.spark.node.VariableNode;
import sootup.spark.test.SparkTestUtil;

public class SimplifySccsTest {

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

  /** The types each node points to */
  private static Map<Node, Set<Type>> types(PointsToAnalysis pta) {
    return pta.getPointsToMap().entrySet().stream()
        .collect(
            Collectors.toMap(
                Map.Entry::getKey,
                e ->
                    e.getValue().stream()
                        .map(AllocationNode::getType)
                        .collect(Collectors.toSet())));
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
  @SuppressWarnings("deprecation")
  public void optionHasNoEffect() {
    Map<Node, Set<Type>> byDefault = types(pointsTo(SparkOptions.defaultOptions()));
    Map<Node, Set<Type>> withOption =
        types(pointsTo(SparkOptions.builder().simplifySccs(true).build()));
    assertFalse(byDefault.isEmpty());
    assertEquals(byDefault, withOption);
  }

  @Test
  public void variablesOfACycleShareOneSet() {
    // a, b and t are assigned to each other in a loop
    List<Set<AllocationNode>> sets =
        setsOfMainWith(pointsTo(SparkOptions.defaultOptions()), "SimplifySccs$B");
    assertTrue(distinctInstances(sets) < sets.size());
  }
}
