/** An A and a B are stored through a view of an A[] or a B[]; the A[] can only hold the A. */
public class ArrayElementTypes {

    static class A {
    }

    static class B {
    }

    static Object first(Object[] array) {
        return array[0];
    }

    public static void main(String[] args) {
        A[] as = new A[1];
        B[] bs = new B[1];
        Object[] either = args.length > 0 ? as : bs;
        either[0] = args.length > 1 ? new A() : new B();
        first(as);
    }
}
