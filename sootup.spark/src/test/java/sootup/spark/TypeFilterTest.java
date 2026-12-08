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
}
