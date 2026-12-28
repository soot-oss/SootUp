package sootup.spark.test;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import sootup.core.signatures.FieldSignature;
import sootup.core.signatures.MethodSignature;
import sootup.core.types.ClassType;
import sootup.spark.IncrementalPointsToAnalysis;
import sootup.spark.IncrementalPointsToAnalysis.HeapKey;
import sootup.spark.PAG;
import sootup.spark.SparkOptions;
import sootup.spark.node.AllocationNode;
import sootup.spark.node.VariableNode;

/** {@link IncrementalPointsToAnalysis#getHeap()} gives the fields of the objects */
public class HeapTest {

  private final ClassType containerType = SparkTestUtil.idFactory.getClassType("Container");
  private final ClassType valueType = SparkTestUtil.idFactory.getClassType("Value");
  private final MethodSignature method =
      SparkTestUtil.idFactory.getMethodSignature(
          SparkTestUtil.idFactory.getClassType("Main"),
          SparkTestUtil.idFactory.getMainSubSignature());
  private final FieldSignature first =
      SparkTestUtil.idFactory.getFieldSignature("first", containerType, valueType);
  private final FieldSignature second =
      SparkTestUtil.idFactory.getFieldSignature("second", containerType, valueType);

  @Test
  public void heapHasTheStoredObjectsPerObjectAndField() {
    AllocationNode container = SparkTestUtil.alloc(containerType, 1L, method);
    AllocationNode otherContainer = SparkTestUtil.alloc(containerType, 2L, method);
    AllocationNode value = SparkTestUtil.alloc(valueType, 3L, method);
    AllocationNode otherValue = SparkTestUtil.alloc(valueType, 4L, method);
    VariableNode c = SparkTestUtil.var(containerType, "c", method);
    VariableNode d = SparkTestUtil.var(containerType, "d", method);
    VariableNode v = SparkTestUtil.var(valueType, "v", method);
    VariableNode w = SparkTestUtil.var(valueType, "w", method);
    IncrementalPointsToAnalysis pta =
        new IncrementalPointsToAnalysis(new PAG(SparkOptions.defaultOptions()));

    // c = new Container(); d = new Container(); v = new Value(); w = new Value()
    pta.addEdge(container, c);
    pta.addEdge(otherContainer, d);
    pta.addEdge(value, v);
    pta.addEdge(otherValue, w);
    // c.first = v; c.second = w; d.first = w
    pta.addEdge(v, SparkTestUtil.fieldRef(c, first, valueType, method));
    pta.addEdge(w, SparkTestUtil.fieldRef(c, second, valueType, method));
    pta.addEdge(w, SparkTestUtil.fieldRef(d, first, valueType, method));
    pta.propagate();

    assertEquals(
        Map.of(
            new HeapKey(container, first), Set.of(value),
            new HeapKey(container, second), Set.of(otherValue),
            new HeapKey(otherContainer, first), Set.of(otherValue)),
        pta.getHeap());
  }
}
