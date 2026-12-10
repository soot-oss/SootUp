public class ReflectiveArgumentPositions {

    public static void main(String[] args) throws Exception {
        Target target = new Target();
        Object first = new First();
        Object second = new Second();
        // javac fills the array of the varargs call: first at index 0, second at index 1
        Target.class.getMethod("pair", Object.class, Object.class).invoke(target, first, second);

        // three arguments, so that only other(...) fits, and pair(...) only fits the call above
        Object[] escaping = {first, second, first};
        keep(escaping);
        Target.class.getMethod("other", Object.class, Object.class, Object.class).invoke(target, escaping);
    }

    static void keep(Object[] array) {}

    public static class Target {
        public Object pair(Object a, Object b) {
            return a;
        }

        public Object other(Object a, Object b, Object c) {
            return a;
        }
    }

    public static class First {}

    public static class Second {}
}
