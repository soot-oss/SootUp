/** Absent and AbsentClass are not in the view, i.e. their class files are missing. */
public class UnknownSupertypes {

  interface Absent {}

  static class AbsentClass {}

  interface Known {}

  static class Open {}

  static final class Closed {}

  static class WithUnknownInterface implements Absent {}

  static class WithUnknownSuperclass extends AbsentClass {}
}
