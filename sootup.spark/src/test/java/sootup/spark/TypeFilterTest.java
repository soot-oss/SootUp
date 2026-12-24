package sootup.spark;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import sootup.core.types.ArrayType;
import sootup.core.types.ClassType;
import sootup.core.types.PrimitiveType;
import sootup.core.types.UnknownType;
import sootup.spark.test.SparkTestUtil;

public class TypeFilterTest {

  private final TypeFilter filter = new TypeFilter(SparkTestUtil.view, true);

  private static ClassType type(String name) {
    return SparkTestUtil.idFactory.getClassType("DeclaredTypeDispatch$" + name);
  }

  @Test
  public void holdsSubtypesOnly() {
    assertTrue(filter.canHold(type("Job"), type("MyJob")));
    assertTrue(filter.canHold(type("MyJob"), type("MyJob")));
    assertFalse(filter.canHold(type("MyJob"), type("OtherJob")));
    assertFalse(filter.canHold(type("MyJob"), type("Job")));
  }

  @Test
  public void keepsWhatTheHierarchyCannotDecide() {
    // a class that is not in the view, and declared types that are no reference types
    assertTrue(filter.canHold(type("MyJob"), SparkTestUtil.idFactory.getClassType("not.There")));
    assertTrue(filter.canHold(UnknownType.getInstance(), type("OtherJob")));
    assertTrue(filter.canHold(PrimitiveType.getInt(), type("OtherJob")));
  }

  @Test
  public void arraysHoldArraysOfSubtypes() {
    ArrayType myJobs = SparkTestUtil.idFactory.getArrayType(type("MyJob"), 1);
    ArrayType jobs = SparkTestUtil.idFactory.getArrayType(type("Job"), 1);
    assertTrue(filter.canHold(jobs, myJobs));
    assertFalse(filter.canHold(myJobs, jobs));
    assertFalse(filter.canHold(myJobs, type("MyJob")));
  }

  @Test
  public void ignoringTypesHoldsEverything() {
    TypeFilter none = new TypeFilter(SparkTestUtil.view, false);
    assertTrue(none.canHold(type("MyJob"), type("OtherJob")));
  }

  private static ClassType unknown(String name) {
    return SparkTestUtil.idFactory.getClassType("UnknownSupertypes$" + name);
  }

  /** An interface that is not in the view can extend other interfaces, but no class. */
  @Test
  public void unknownInterfaceOnlyAddsInterfaces() {
    assertTrue(filter.canHold(unknown("Known"), unknown("WithUnknownInterface")));
    assertFalse(filter.canHold(unknown("Open"), unknown("WithUnknownInterface")));
    assertFalse(filter.canHold(unknown("Closed"), unknown("WithUnknownInterface")));
  }

  /** A superclass that is not in the view can extend every class that is not final. */
  @Test
  public void unknownSuperclassAddsNoFinalClass() {
    assertTrue(filter.canHold(unknown("Known"), unknown("WithUnknownSuperclass")));
    assertTrue(filter.canHold(unknown("Open"), unknown("WithUnknownSuperclass")));
    assertFalse(filter.canHold(unknown("Closed"), unknown("WithUnknownSuperclass")));
  }

  /** Absent is in the hierarchy, as a supertype, but there is no class file for it. */
  @Test
  public void declaredTypeThatIsNotInTheViewHoldsEverything() {
    assertTrue(filter.canHold(unknown("Absent"), unknown("WithUnknownInterface")));
    assertTrue(filter.canHold(unknown("Absent"), unknown("WithUnknownSuperclass")));
    assertTrue(filter.canHold(unknown("AbsentClass"), unknown("WithUnknownInterface")));
  }

  @Test
  public void unknownSupertypesOfArrayElements() {
    ArrayType known = SparkTestUtil.idFactory.getArrayType(unknown("Known"), 1);
    ArrayType open = SparkTestUtil.idFactory.getArrayType(unknown("Open"), 1);
    ArrayType objects = SparkTestUtil.idFactory.getArrayType(unknown("WithUnknownInterface"), 1);
    assertTrue(filter.canHold(known, objects));
    assertFalse(filter.canHold(open, objects));
    assertFalse(filter.canHold(unknown("Known"), objects));
  }
}
