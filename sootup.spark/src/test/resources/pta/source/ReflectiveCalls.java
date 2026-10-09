public class ReflectiveCalls {

    public static void main(String[] args) throws Exception {
        Receiver receiver = new Receiver();
        Object argument = new Object();
        Object result = Receiver.class.getMethod("echo", Object.class).invoke(receiver, argument);
        Object created = Class.forName("ReflectiveCalls$Created").newInstance();
        Object again = receiver.getClass().newInstance();
    }

    public static class Base {
        public Object echo(Object o) {
            return null;
        }
    }

    public interface Greeting {
        default Object greet(Object o) {
            return o;
        }
    }

    public static class Receiver extends Base implements Greeting {
        public Object echo(Object o) {
            return o;
        }

        public void noArguments() {}

        public Object twoArguments(Object a, Object b) {
            return a;
        }

        public int primitive(int i) {
            return i;
        }
    }

    public static class Created {}
}
