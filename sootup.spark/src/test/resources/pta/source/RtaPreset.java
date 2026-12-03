public class RtaPreset {

    static Object sink;

    public static void main(String[] args) {
        Shape s = new Circle();
        sink = new Square(); // never flows to s
        sink = new Unrelated();
        sink = new Cell[1][1];
        int number = args.length;
        int copy = number;
        s.area(); // points-to: Circle; RTA: Circle and Square; CHA: also Triangle and Base
        Runnable r = () -> lambdaTarget(s);
        r.run();
    }

    static void lambdaTarget(Shape s) {
    }

    interface Shape {
        int area();
    }

    static class Circle implements Shape {
        public int area() {
            return 1;
        }
    }

    static class Square implements Shape {
        public int area() {
            return 2;
        }
    }

    // never instantiated
    static class Triangle implements Shape {
        public int area() {
            return 3;
        }
    }

    static class Base {
        public int area() {
            return 4;
        }
    }

    // instantiated, but not a Shape
    static class Unrelated extends Base {
    }

    // a Shape that runs Base.area(), but never instantiated
    static class InheritsArea extends Base implements Shape {
    }

    static class Cell {
    }

}
