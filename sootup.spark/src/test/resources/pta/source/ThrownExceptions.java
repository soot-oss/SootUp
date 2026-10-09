public class ThrownExceptions {

    public static void main(String[] args) {
        try {
            thrower();
        } catch (RuntimeException e) {
            Object caught = e;
        }
    }

    static void thrower() {
        throw new IllegalStateException();
    }
}
