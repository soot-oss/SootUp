public class ClinitAllocation {

    public static void main(String[] args) {
        Object fromField = Holder.obj;
        Child child = new Child();
        Object fromCall = Factory.create();
    }

    static class Holder {
        static Object obj = new Object();
    }

    static class Parent {
        static Object parentObj = new Object();
    }

    static class Child extends Parent {
        static Object childObj = new Object();
    }

    static class Factory {
        static Object cached = new Object();

        static Object create() {
            return cached;
        }
    }
}
