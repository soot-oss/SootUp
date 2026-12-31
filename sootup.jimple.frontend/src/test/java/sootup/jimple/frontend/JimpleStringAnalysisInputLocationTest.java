package sootup.jimple.frontend;

/*-
 * #%L
 * Soot
 * %%
 * Copyright (C) 2018-2024 Markus Schmidt
 * %%
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as
 * published by the Free Software Foundation, either version 2.1 of the
 * License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Lesser Public License for more details.
 *
 * You should have received a copy of the GNU General Lesser Public
 * License along with this program.  If not, see
 * <http://www.gnu.org/licenses/lgpl-2.1.html>.
 * #L%
 */

import static org.junit.jupiter.api.Assertions.*;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import sootup.core.model.ClassModifier;
import sootup.core.model.FieldModifier;
import sootup.core.model.MethodModifier;
import sootup.core.model.SourceType;
import sootup.core.signatures.MethodSignature;
import sootup.core.types.ClassType;
import sootup.core.types.VoidType;
import sootup.core.views.View;
import sootup.interceptors.DeadAssignmentEliminator;
import sootup.java.core.views.JavaView;

public class JimpleStringAnalysisInputLocationTest {

  @Test
  @ResourceLock(Resources.LOCALE)
  public void testModifiersUnderTurkishLocale() {
    Locale original = Locale.getDefault();
    try {
      Locale.setDefault(Locale.forLanguageTag("tr-TR"));
      String source = "public class Example { private int field; public void run() { return; } }";
      JavaView view = new JavaView(new JimpleStringAnalysisInputLocation(source));
      var type = view.getIdentifierFactory().getClassType("Example");
      var clazz = view.getClass(type).orElseThrow();
      assertEquals("public", ClassModifier.toString(EnumSet.copyOf(clazz.getModifiers())));
      var field = clazz.getFields().iterator().next();
      assertEquals("private", FieldModifier.toString(EnumSet.copyOf(field.getModifiers())));
      var method = clazz.getMethods().iterator().next();
      assertEquals("public", MethodModifier.toString(EnumSet.copyOf(method.getModifiers())));
    } finally {
      Locale.setDefault(original);
    }
  }

  @Test
  public void testInvalidInput() {
    String methodStr = "This is not Jimple its just a Sentence.";
    assertThrows(
        IllegalArgumentException.class,
        () -> {
          JimpleStringAnalysisInputLocation analysisInputLocation =
              new JimpleStringAnalysisInputLocation(methodStr);
          JavaView view = new JavaView(analysisInputLocation);
          analysisInputLocation.getClassSources(view);
        });
  }

  @Test
  public void test() {

    String methodStr =
        "class DummyClass extends java.lang.Object {\n\t"
            + "void banana(){\n\t\t"
            + "params = new java.security.AlgorithmParameters;\n\t\t"
            + "return;\n\t"
            + "}\n"
            + "}";

    JimpleStringAnalysisInputLocation analysisInputLocation =
        new JimpleStringAnalysisInputLocation(
            methodStr,
            SourceType.Application,
            Collections.singletonList(new DeadAssignmentEliminator()));

    View view = new JavaView(Collections.singletonList(analysisInputLocation));
    assertNotNull(view.getIdentifierFactory().getClassType("DummyClass"));

    MethodSignature methodSig =
        view.getIdentifierFactory()
            .getMethodSignature(
                view.getIdentifierFactory().getClassType("DummyClass"),
                "banana",
                VoidType.getInstance(),
                Collections.emptyList());
    assertTrue(view.getMethod(methodSig).isPresent());
  }

  @Test
  public void testGetNonExistingClass() {

    JimpleStringAnalysisInputLocation analysisInputLocation =
        new JimpleStringAnalysisInputLocation(
            "class DummyClass extends java.lang.Object {\n\t"
                + "void banana(){\n\t\t"
                + "params = new java.security.AlgorithmParameters;\n\t\t"
                + "return;\n\t"
                + "}\n"
                + "}");
    JavaView view = new JavaView(analysisInputLocation);
    ClassType nonExistientClassType = view.getIdentifierFactory().getClassType("NotDummyClass");
    assertTrue(view.getClass(nonExistientClassType).isEmpty());
  }

  @Test
  public void testCachingSameView() {
    String methodStr =
        "class DummyClass extends java.lang.Object {\n\t"
            + "void banana(){\n\t\t"
            + "params = new java.security.AlgorithmParameters;\n\t\t"
            + "return;\n\t"
            + "}\n"
            + "}";

    JimpleStringAnalysisInputLocation analysisInputLocation =
        new JimpleStringAnalysisInputLocation(methodStr);
    JavaView view = new JavaView(analysisInputLocation);

    ClassType dummyClassType = view.getIdentifierFactory().getClassType("DummyClass");
    var firstAccess = analysisInputLocation.getClassSource(dummyClassType, view);
    assertTrue(firstAccess.isPresent());

    var secondAccess = analysisInputLocation.getClassSource(dummyClassType, view);
    assertTrue(secondAccess.isPresent());
    assertSame(firstAccess.get(), secondAccess.get());
  }

  @Test
  public void testCachingDifferentViews() {
    String methodStr =
        "class DummyClass extends java.lang.Object {\n\t"
            + "void banana(){\n\t\t"
            + "params = new java.security.AlgorithmParameters;\n\t\t"
            + "return;\n\t"
            + "}\n"
            + "}";

    JimpleStringAnalysisInputLocation analysisInputLocation =
        new JimpleStringAnalysisInputLocation(methodStr);
    JavaView view1 = new JavaView(analysisInputLocation);
    JavaView view2 = new JavaView(analysisInputLocation);

    ClassType dummyClassType1 = view1.getIdentifierFactory().getClassType("DummyClass");
    var firstViewAccess = analysisInputLocation.getClassSource(dummyClassType1, view1);
    assertTrue(firstViewAccess.isPresent());

    ClassType dummyClassType2 = view2.getIdentifierFactory().getClassType("DummyClass");
    var secondViewAccess = analysisInputLocation.getClassSource(dummyClassType2, view2);
    assertTrue(secondViewAccess.isPresent());
    assertNotSame(firstViewAccess.get(), secondViewAccess.get());
  }

  @Test
  public void testTrapUntilEndOfBody() {
    // the JimplePrinter appends a labeled nop to denote the end of a Trap covering the last Stmt
    String methodStr =
        "class DummyClass extends java.lang.Object {\n"
            + "  java.lang.Object foo() {\n"
            + "    DummyClass this;\n"
            + "    java.lang.Throwable e;\n"
            + "    this := @this: DummyClass;\n"
            + "  label1:\n"
            + "    return this;\n"
            + "  label2:\n"
            + "    e := @caughtexception;\n"
            + "    throw e;\n"
            + "  label3:\n"
            + "    nop;\n"
            + "  catch java.lang.Exception from label1 to label2 with label2;\n"
            + "  catch java.lang.Throwable from label2 to label3 with label2;\n"
            + "  }\n"
            + "}";

    JimpleStringAnalysisInputLocation analysisInputLocation =
        new JimpleStringAnalysisInputLocation(
            methodStr, SourceType.Application, Collections.emptyList());
    View view = new JavaView(Collections.singletonList(analysisInputLocation));
    ClassType dummyClass = view.getIdentifierFactory().getClassType("DummyClass");
    MethodSignature methodSig =
        view.getIdentifierFactory()
            .getMethodSignature(
                dummyClass, "foo", "java.lang.Object", Collections.<String>emptyList());
    assertEquals(4, view.getMethod(methodSig).get().getBody().getStmts().size());
  }
}
