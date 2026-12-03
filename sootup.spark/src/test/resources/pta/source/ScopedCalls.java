public class ScopedCalls {

    public static void main(String[] args) {
        Object o = Library.first();
    }

    static class Library {
        static Object first() {
            return second();
        }

        static Object second() {
            return third();
        }

        static Object third() {
            return new Object();
        }
    }
}
