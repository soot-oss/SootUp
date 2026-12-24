package sootup.spark.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import sootup.callgraph.scope.CallResolver;
import sootup.core.jimple.Jimple;
import sootup.core.model.SootMethod;
import sootup.core.signatures.MethodSignature;
import sootup.java.core.views.JavaView;
import sootup.spark.NativeMethodModel;
import sootup.spark.Spark;
import sootup.spark.SparkOptions;

/**
 * Objects that pass through JDK methods without a body. Each case of {@code NativeFlows} and {@code
 * NativeEdgeCases} calls a method of its nested class {@code A} or {@code E} that is only reached
 * if the object is found.
 */
public class NativeMethodsTest {

  private static final String NOT_STORED = "controlNeverStored";

  private static Spark spark(JavaView view, String mainClass, boolean simulateNatives) {
    MethodSignature main =
        view.getIdentifierFactory()
            .parseMethodSignature("<" + mainClass + ": void main(java.lang.String[])>");
    return Spark.builder()
        .view(view)
        .entryPoints(List.of(main))
        .callResolver(CallResolver.all())
        .sparkOptions(SparkOptions.builder().onFlyCallGraph(true).build())
        .nativeMethodModels(simulateNatives ? NativeMethodModel.jdk() : List.of())
        .build();
  }

  /** Methods of the nested class {@code targetClass} that are not reached. */
  private static Set<String> missed(
      JavaView view, String mainClass, String targetClass, boolean simulateNatives) {
    Set<MethodSignature> reached =
        spark(view, mainClass, simulateNatives).getCallGraph().getMethodSignatures();
    return view
        .getClass(view.getIdentifierFactory().getClassType(targetClass))
        .get()
        .getMethods()
        .stream()
        .map(SootMethod::getSignature)
        .filter(m -> !reached.contains(m))
        .map(MethodSignature::getName)
        .collect(Collectors.toCollection(TreeSet::new));
  }

  /** Accesses in the program itself, without the JDK in the view. */
  @Test
  public void accessesWithoutTheJdk() {
    Set<String> modeled =
        Set.of("varHandle", "fieldUpdater", "unsafe", "arraycopy", "arrayClone", "objectClone");
    Set<String> missed = missed(SparkTestUtil.view, "NativeFlows", "NativeFlows$A", true);
    assertTrue(modeled.stream().noneMatch(missed::contains), missed.toString());
    assertTrue(missed.contains(NOT_STORED));
    assertTrue(
        missed(SparkTestUtil.view, "NativeFlows", "NativeFlows$A", false).containsAll(modeled));
  }

  /**
   * Reads, static fields and array elements through {@code Unsafe} and {@code VarHandle}, accessors
   * reached through casts or parameters, arrays declared as {@code Object}, and {@code
   * Unsafe.allocateInstance}. Accessors whose field cannot be found are ignored, as is the {@code
   * clone()} of a class that overrides it.
   */
  @Test
  public void lessCommonAccesses() {
    Set<String> modeled =
        Set.of(
            "unsafeRead",
            "unsafeArray",
            "unsafeStatic",
            "handleRead",
            "handleArray",
            "handleStatic",
            "weakCompareAndSet",
            "unknownHandleOnArray",
            "castHandle",
            "objectArraycopy",
            "allocateInstance");
    Set<String> missed = missed(SparkTestUtil.view, "NativeEdgeCases", "NativeEdgeCases$E", true);
    assertEquals(Set.of("controlUnknownClass", "controlOwnClone"), missed);
    assertTrue(
        missed(SparkTestUtil.view, "NativeEdgeCases", "NativeEdgeCases$E", false)
            .containsAll(modeled));
  }

  /** Without the JDK in the view, {@code Thread.currentThread()} returns the main thread. */
  @Test
  public void currentThread() {
    JavaView view = SparkTestUtil.view;
    MethodSignature c16 =
        view.getIdentifierFactory().parseMethodSignature("<NativeEdgeCases: void c16()>");
    var current =
        Jimple.newStaticFieldRef(
            view.getIdentifierFactory()
                .parseFieldSignature("<NativeEdgeCases: java.lang.Thread current>"));
    for (boolean simulateNatives : new boolean[] {true, false}) {
      int objects =
          spark(view, "NativeEdgeCases", simulateNatives)
              .getPointsToAnalysis()
              .reachingObjects(current, c16)
              .size();
      assertEquals(simulateNatives ? 1 : 0, objects, "simulateNatives=" + simulateNatives);
    }
  }
}
