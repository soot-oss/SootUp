public class ConstantStores {

  static class Box {
    Object content;
  }

  public static void main(String[] args) {
    Box box = new Box();
    box.content = "field";
    Object fromField = box.content;

    Object[] array = new Object[1];
    array[0] = "element";
    Object fromArray = array[0];

    Box filled = new Box();
    fill(filled);
    Object fromCallee = filled.content;
  }

  static void fill(Box target) {
    target.content = "callee";
  }
}
