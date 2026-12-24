/** Two classes run different versions of a method, and two calls of it in one method. */
public class ReceiverObjects {

  static class Base {
    Object self() {
      return this;
    }
  }

  static class Derived extends Base {
    @Override
    Object self() {
      Object derivedSelf = this;
      return new Object[] {derivedSelf};
    }
  }

  static Object identity(Object o) {
    return o;
  }

  public static void main(String[] args) {
    Base either = args.length > 0 ? new Base() : new Derived();
    Object fromEither = either.self();

    Object first = identity("same");
    Object second = identity("same");
    Object other = "other";
  }
}
