package sootup.spark.test;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import sootup.callgraph.scope.CallResolver;
import sootup.core.model.SootMethod;
import sootup.core.signatures.MethodSignature;
import sootup.java.core.views.JavaView;
import sootup.spark.Spark;
import sootup.spark.SparkOptions;

/**
 * Objects that pass through JDK methods without a body. Each case of {@code NativeFlows} calls a
 * method of {@code NativeFlows$A} that is only reached if the object is found.
 */
public class NativeMethodsTest {

  private static final String NOT_STORED = "controlNeverStored";

  /** Methods of the class A that are not reached. */
  private static Set<String> missed(JavaView view, boolean simulateNatives) {
    MethodSignature main =
        view.getIdentifierFactory()
            .parseMethodSignature("<NativeFlows: void main(java.lang.String[])>");
    Set<MethodSignature> reached =
        Spark.builder()
            .view(view)
            .entryPoints(List.of(main))
            .callResolver(CallResolver.all())
            .sparkOptions(
                SparkOptions.builder()
                    .onFlyCallGraph(true)
                    .simulateNatives(simulateNatives)
                    .build())
            .build()
            .getCallGraph()
            .getMethodSignatures();
    return view
        .getClass(view.getIdentifierFactory().getClassType("NativeFlows$A"))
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
    Set<String> missed = missed(SparkTestUtil.view, true);
    assertTrue(modeled.stream().noneMatch(missed::contains), missed.toString());
    assertTrue(missed.contains(NOT_STORED));
    assertTrue(missed(SparkTestUtil.view, false).containsAll(modeled));
  }
}
