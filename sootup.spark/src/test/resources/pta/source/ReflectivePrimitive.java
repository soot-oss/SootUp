import java.lang.reflect.Method;

/** A reflective call that unboxes its argument. */
public class ReflectivePrimitive {

  static void target(int number, Object object) {
    int sameNumber = number;
    Object sameObject = object;
  }

  public static void main(String[] args) throws Exception {
    Method method = ReflectivePrimitive.class.getDeclaredMethod("target", int.class, Object.class);
    Object[] arguments = {new Object(), new Object()};
    method.invoke(null, arguments);
  }
}
