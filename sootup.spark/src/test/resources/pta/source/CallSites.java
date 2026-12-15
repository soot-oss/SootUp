/** Two calls of the same method signature on receivers of different types. */
public class CallSites {

  interface Source {
    Object get();
  }

  static class Strings implements Source {
    public Object get() {
      return new StringBuilder();
    }
  }

  static class Numbers implements Source {
    public Object get() {
      return new Object[0];
    }
  }

  public static void main(String[] args) {
    Strings strings = new Strings();
    Numbers numbers = new Numbers();
    Object fromStrings = strings.get();
    Object fromNumbers = numbers.get();
  }
}
