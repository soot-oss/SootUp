/** Calls on class constants, and an object of a class whose interface is not in the view. */
public class ClassConstants {

  public static void main(String[] args) {
    Class<?> type = ClassConstants.class;
    Class<?> same = ClassConstants.class;
    Class<?> array = String[].class;
    boolean assertions = type.desiredAssertionStatus();
  }
}
