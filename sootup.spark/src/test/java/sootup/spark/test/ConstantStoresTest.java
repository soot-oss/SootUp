package sootup.spark.test;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Collections;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import sootup.core.jimple.common.Local;
import sootup.core.model.Body;
import sootup.core.signatures.MethodSignature;
import sootup.core.types.ClassType;
import sootup.spark.Engine;
import sootup.spark.PointsToAnalysis;
import sootup.spark.Spark;
import sootup.spark.SparkOptions;

/**
 * Constants that Jimple stores into a field or an array without assigning them to a local first.
 */
public class ConstantStoresTest {

  private final ClassType mainClass = SparkTestUtil.idFactory.getClassType("ConstantStores");
  private final MethodSignature mainSig =
      SparkTestUtil.idFactory.getMethodSignature(
          mainClass, SparkTestUtil.idFactory.getMainSubSignature());

  @BeforeEach
  public void reset() {
    Engine.resetAllocCount();
  }

  /** The types of the objects that the local of the main method points to */
  private Set<String> reachingTypes(boolean onTheFly, String localName) {
    PointsToAnalysis pta =
        Spark.builder()
            .view(SparkTestUtil.view)
            .entryPoints(Collections.singletonList(mainSig))
            .sparkOptions(SparkOptions.builder().onFlyCallGraph(onTheFly).build())
            .build()
            .getPointsToAnalysis();
    return pta.reachingObjects(local(localName), mainSig).stream()
        .map(o -> o.getType().toString())
        .collect(Collectors.toSet());
  }

  /** The local of the main method with the name */
  private Local local(String name) {
    Body body = SparkTestUtil.view.getMethod(mainSig).get().getBody();
    return body.getLocals().stream()
        .filter(l -> l.getName().equals(name))
        .findFirst()
        .orElseThrow(() -> new AssertionError("no local " + name + " in " + body));
  }

  /** {@code box.content = "field"} and a load from the same field */
  @ParameterizedTest(name = "onTheFly={0}")
  @ValueSource(booleans = {false, true})
  public void constantStoredIntoFieldIsLoaded(boolean onTheFly) {
    assertEquals(Collections.singleton("java.lang.String"), reachingTypes(onTheFly, "fromField"));
  }

  /** {@code array[0] = "element"} and a load from the same array */
  @ParameterizedTest(name = "onTheFly={0}")
  @ValueSource(booleans = {false, true})
  public void constantStoredIntoArrayIsLoaded(boolean onTheFly) {
    assertEquals(Collections.singleton("java.lang.String"), reachingTypes(onTheFly, "fromArray"));
  }

  /** The base of the store receives its object only through the call. */
  @ParameterizedTest(name = "onTheFly={0}")
  @ValueSource(booleans = {false, true})
  public void constantStoredInCalleeIsLoadedInCaller(boolean onTheFly) {
    assertEquals(Collections.singleton("java.lang.String"), reachingTypes(onTheFly, "fromCallee"));
  }
}
