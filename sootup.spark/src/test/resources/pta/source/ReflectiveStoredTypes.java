public class ReflectiveStoredTypes {

    public static void main(String[] args) throws Exception {
        Target target = new Target();
        // The argument is not allocated in the program
        String argument = args[0];
        Target.class.getMethod("takesString", String.class).invoke(target, argument);
    }

    public static class Target {
        public void takesString(String s) {}

        public void takesInteger(Integer i) {}

        public void takesList(java.util.List<?> l) {}
    }
}
