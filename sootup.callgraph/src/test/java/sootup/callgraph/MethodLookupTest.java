package sootup.callgraph;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Collections;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import sootup.core.model.SootMethod;
import sootup.core.model.SourceType;
import sootup.core.signatures.MethodSignature;
import sootup.core.types.ClassType;
import sootup.java.bytecode.frontend.inputlocation.DefaultRuntimeAnalysisInputLocation;
import sootup.java.bytecode.frontend.inputlocation.JavaClassPathAnalysisInputLocation;
import sootup.java.core.JavaIdentifierFactory;
import sootup.java.core.views.JavaView;

public class MethodLookupTest {

  private static JavaView view;
  private static JavaIdentifierFactory factory;

  @BeforeAll
  static void setUp() {
    view = new JavaView(new DefaultRuntimeAnalysisInputLocation());
    factory = view.getIdentifierFactory();
  }

  private static MethodSignature sig(String s) {
    return factory.parseMethodSignature(s);
  }

  private static Optional<MethodSignature> find(MethodLookup lookup, String s) {
    return lookup.find(sig(s)).map(SootMethod::getSignature);
  }

  @Test
  public void superclassChain() {
    MethodLookup lookup = new MethodLookup(view);
    assertEquals(
        Optional.of(sig("java.lang.Object#getClass(): java.lang.Class")),
        find(lookup, "java.lang.String#getClass(): java.lang.Class"));
  }

  @Test
  public void defaultMethod() {
    MethodLookup lookup = new MethodLookup(view);
    assertEquals(
        Optional.of(sig("java.util.Collection#stream(): java.util.stream.Stream")),
        find(lookup, "java.util.ArrayList#stream(): java.util.stream.Stream"));
  }

  @Test
  public void abstractFoundButNotConcrete() {
    MethodLookup lookup = new MethodLookup(view);
    MethodSignature get = sig("java.util.AbstractList#get(int): java.lang.Object");
    assertTrue(lookup.find(get).orElseThrow().isAbstract());
    assertFalse(lookup.findConcrete(get).isPresent());
  }

  @Test
  public void signaturePolymorphic() {
    MethodLookup lookup = new MethodLookup(view);
    assertEquals(
        Optional.of(
            sig("java.lang.invoke.MethodHandle#invokeExact(java.lang.Object[]): java.lang.Object")),
        find(lookup, "<java.lang.invoke.MethodHandle: int invokeExact(java.lang.String,int)>"));
  }

  @Test
  public void staticInterfaceMethodsAreNotInherited() {
    // List.of is static, ArrayList does not inherit it
    MethodLookup lookup = new MethodLookup(view);
    assertFalse(find(lookup, "<java.util.ArrayList: java.util.List of()>").isPresent());
  }

  @Test
  public void interfaceReferenceSkipsNonPublicMethodsOfObject() {
    // Object.clone is protected, an interface does not get it
    MethodLookup lookup = new MethodLookup(view);
    assertFalse(find(lookup, "<java.util.List: java.lang.Object clone()>").isPresent());
    assertEquals(
        Optional.of(sig("<java.lang.Object: java.lang.String toString()>")),
        find(lookup, "<java.lang.Runnable: java.lang.String toString()>"));
  }

  @Test
  public void dispatchSelectsTheOverrideOfTheReceiverClass() {
    MethodLookup lookup = new MethodLookup(view);
    assertEquals(
        Optional.of(sig("java.util.ArrayList#size(): int")),
        lookup
            .dispatch(
                factory.getClassType("java.util.ArrayList"), sig("java.util.List#size(): int"))
            .map(SootMethod::getSignature));
    // inherited default method
    assertEquals(
        Optional.of(sig("java.util.Collection#stream(): java.util.stream.Stream")),
        lookup
            .dispatch(
                factory.getClassType("java.util.ArrayList"),
                sig("java.util.List#stream(): java.util.stream.Stream"))
            .map(SootMethod::getSignature));
    SootMethod size = lookup.find(sig("java.util.List#size(): int")).orElseThrow();
    assertSame(
        lookup.select(factory.getClassType("java.util.ArrayList"), size),
        lookup.select(factory.getClassType("java.util.ArrayList"), size));
  }

  @Test
  public void missAndHitCached() {
    MethodLookup lookup = new MethodLookup(view);
    MethodSignature missing = sig("java.lang.String#noSuchMethod(): void");
    assertFalse(lookup.find(missing).isPresent());
    assertFalse(lookup.find(missing).isPresent());
    MethodSignature hit = sig("java.lang.String#getClass(): java.lang.Class");
    assertSame(lookup.find(hit), lookup.find(hit));
    // unknown class
    assertFalse(lookup.find(sig("does.not.Exist#m(): void")).isPresent());
  }

  @Test
  public void staticHelpersAgree() {
    MethodLookup lookup = new MethodLookup(view);
    for (String s :
        new String[] {
          "java.lang.String#getClass(): java.lang.Class",
          "java.util.ArrayList#stream(): java.util.stream.Stream",
          "java.util.AbstractList#get(int): java.lang.Object",
        }) {
      assertEquals(
          AbstractCallGraphAlgorithm.findConcreteMethod(view, sig(s)).map(SootMethod::getSignature),
          find(lookup, s),
          s);
    }
  }

  private static Optional<MethodSignature> dispatch(
      MethodLookup lookup, String receiver, String sig) {
    return lookup
        .dispatch(lookup.getView().getIdentifierFactory().getClassType(receiver), sig(sig))
        .map(SootMethod::getSignature);
  }

  /** The receivers of {@code callgraph/MethodLookup}, whose class {@code ml.Missing} is absent */
  private static MethodLookup dispatchFixture() {
    return new MethodLookup(
        new JavaView(
            List.of(
                new DefaultRuntimeAnalysisInputLocation(
                    SourceType.Library, Collections.emptyList()),
                new JavaClassPathAnalysisInputLocation(
                    "src/test/resources/callgraph/MethodLookup/binary",
                    SourceType.Application,
                    Collections.emptyList()))));
  }

  @Test
  public void dispatchRefusesReceiversThatCannotBeAtTheCall() {
    // the JVM runs a call that names List only on Lists, String.isEmpty() is not selected
    MethodLookup lookup = new MethodLookup(view);
    assertEquals(
        Optional.empty(),
        dispatch(lookup, "java.lang.String", "<java.util.List: boolean isEmpty()>"));
    MethodLookup fixture = dispatchFixture();
    assertEquals(
        Optional.empty(),
        dispatch(
            fixture,
            "ml.Unrelated",
            "<java.util.concurrent.Executor: void execute(java.lang.Runnable)>"));
    assertEquals(
        Optional.empty(), dispatch(fixture, "ml.B", "<ml.C: void execute(java.lang.Runnable)>"));
    // without the runtime, java.lang.Object is missing, which does not make B a C
    MethodLookup withoutRuntime =
        new MethodLookup(
            new JavaView(
                new JavaClassPathAnalysisInputLocation(
                    "src/test/resources/callgraph/MethodLookup/binary")));
    assertEquals(
        Optional.empty(),
        dispatch(withoutRuntime, "ml.B", "<ml.C: void execute(java.lang.Runnable)>"));
  }

  @Test
  public void dispatchSelectsAnImplementationInheritedFromAnotherClass() {
    // C implements Executor with the execute(Runnable) of its superclass B, which is no Executor
    MethodLookup fixture = dispatchFixture();
    Optional<MethodSignature> inherited =
        Optional.of(sig("<ml.B: void execute(java.lang.Runnable)>"));
    assertEquals(
        inherited,
        dispatch(
            fixture, "ml.C", "<java.util.concurrent.Executor: void execute(java.lang.Runnable)>"));
    assertEquals(inherited, dispatch(fixture, "ml.C", "<ml.C: void execute(java.lang.Runnable)>"));
  }

  @Test
  public void dispatchKeepsReceiversWithSupertypesOutsideTheView() {
    MethodLookup fixture = dispatchFixture();
    // Orphan may be an Executor through its superclass Missing, which is not in the view
    assertEquals(
        Optional.of(sig("<ml.Orphan: void execute(java.lang.Runnable)>")),
        dispatch(
            fixture,
            "ml.Orphan",
            "<java.util.concurrent.Executor: void execute(java.lang.Runnable)>"));
    // the class that the call names is not in the view
    assertEquals(
        Optional.of(sig("<ml.Unrelated: void execute(java.lang.Runnable)>")),
        dispatch(fixture, "ml.Unrelated", "<does.not.Exist: void execute(java.lang.Runnable)>"));
  }

  @Test
  public void dispatchRefusesReceiversThatTheLocalCannotHold() {
    MethodLookup fixture = dispatchFixture();
    ClassType b = factory.getClassType("ml.B");
    MethodSignature execute = sig("<ml.B: void execute(java.lang.Runnable)>");
    Optional<MethodSignature> selected = Optional.of(execute);
    // a B cannot be in a local of type C, a subclass of B
    assertEquals(
        Optional.empty(),
        fixture.dispatch(b, factory.getClassType("ml.C"), execute).map(SootMethod::getSignature));
    assertEquals(selected, fixture.dispatch(b, b, execute).map(SootMethod::getSignature));
    assertEquals(
        selected,
        fixture
            .dispatch(b, factory.getClassType("java.lang.Object"), execute)
            .map(SootMethod::getSignature));
  }
}
