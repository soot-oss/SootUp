package tfx;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

public class HandleInvoke {
  static class Item {
    Item() {}

    void used() {}
  }

  static class SubItem extends Item {
    void used() {}
  }

  static void target(String s) {}

  static void neverInvoked() {}

  static void staticExact(MethodHandle h) throws Throwable {
    h.invokeExact("x");
  }

  static void virtual(MethodHandle h, Item i) throws Throwable {
    h.invoke(i);
  }

  static void bound(MethodHandle h) throws Throwable {
    h.invokeExact();
  }

  static Item construct(MethodHandle h) throws Throwable {
    return (Item) h.invokeExact();
  }

  static void withArguments(MethodHandle h) throws Throwable {
    h.invokeWithArguments(new Object[] {"y"});
  }

  public static void main(String[] args) throws Throwable {
    MethodHandles.Lookup l = MethodHandles.lookup();
    MethodType noArgs = MethodType.methodType(void.class);
    MethodHandle target =
        l.findStatic(
            HandleInvoke.class, "target", MethodType.methodType(void.class, String.class));
    l.findStatic(HandleInvoke.class, "neverInvoked", noArgs);
    staticExact(target);
    withArguments(target);
    construct(l.findConstructor(Item.class, noArgs));
    MethodHandle used = l.findVirtual(Item.class, "used", noArgs);
    virtual(used, new SubItem());
    bound(used.bindTo(new SubItem()));
    MethodHandle greet = l.findVirtual(Greeter.class, "greet", MethodType.methodType(String.class));
    boundGreet(greet.bindTo(new Impl()));
    dropped(MethodHandles.dropArguments(target, 0, String.class));
    if (args.length > 99) {
      notRun(target);
    }
  }

  // Added after the cases above, so that their line numbers in refl.log stay the same

  interface Greeter {
    String greet();
  }

  static class Impl implements Greeter {
    public String greet() {
      return "hi";
    }
  }

  static String boundGreet(MethodHandle h) throws Throwable {
    return (String) h.invokeExact();
  }

  static void dropped(MethodHandle h) throws Throwable {
    h.invokeExact("a", "b");
  }

  static void notRun(MethodHandle h) throws Throwable {
    h.invokeExact("c");
  }
}
