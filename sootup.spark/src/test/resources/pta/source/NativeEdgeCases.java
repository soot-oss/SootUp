import java.lang.invoke.*; import java.util.concurrent.atomic.*;
/** Less common forms of the accesses in NativeFlows. Each case calls a method of E that is only reached if the object is found. */
public class NativeEdgeCases {
  static class E { void unsafeRead() {} void unsafeArray() {} void unsafeStatic() {} void handleRead() {} void handleArray() {} void handleStatic() {} void weakCompareAndSet() {} void unknownHandleOnArray() {} void castHandle() {} void objectArraycopy() {} void controlUnknownClass() {} void controlOwnClone() {} void allocateInstance() {} }
  static class B implements Cloneable { E e; public B clone() { return new B(); } }
  static final sun.misc.Unsafe U; static final long OFF, SOFF, BASE, OFF2; static final VarHandle V, VS, VA, V2; static final AtomicReferenceFieldUpdater<NativeEdgeCases, E> W;
  volatile E u; static volatile E s; volatile E g; static volatile E sg; volatile E w; static Thread current;
  static {
    try {
      java.lang.reflect.Field t = sun.misc.Unsafe.class.getDeclaredField("theUnsafe"); t.setAccessible(true); U = (sun.misc.Unsafe) t.get(null);
      OFF = U.objectFieldOffset(NativeEdgeCases.class.getDeclaredField("u"));
      java.lang.reflect.Field sf = NativeEdgeCases.class.getDeclaredField("s"); SOFF = U.staticFieldOffset(sf);
      BASE = U.arrayBaseOffset(E[].class);
      OFF2 = U.objectFieldOffset(field()); // not found: the field is computed
      V = MethodHandles.lookup().findVarHandle(NativeEdgeCases.class, "g", E.class);
      VS = MethodHandles.lookup().findStaticVarHandle(NativeEdgeCases.class, "sg", E.class);
      VA = MethodHandles.arrayElementVarHandle(E[].class);
      V2 = handle(); // not found: created elsewhere
      W = AtomicReferenceFieldUpdater.newUpdater(type(), E.class, "w"); // not found: the class is computed
    } catch (Exception e) { throw new Error(e); }
  }
  static java.lang.reflect.Field field() throws Exception { return NativeEdgeCases.class.getDeclaredField("w"); }
  static VarHandle handle() throws Exception { return MethodHandles.lookup().findVarHandle(NativeEdgeCases.class, "w", E.class); }
  static Class<NativeEdgeCases> type() { return NativeEdgeCases.class; }
  static void c1() { NativeEdgeCases c = new NativeEdgeCases(); c.u = new E(); ((E) U.getObject(c, OFF)).unsafeRead(); }
  static void c2() { E[] a = new E[1]; U.putObject(a, BASE, new E()); a[0].unsafeArray(); }
  static void c3() { U.putObject(NativeEdgeCases.class, SOFF, new E()); s.unsafeStatic(); }
  static void c4() { NativeEdgeCases c = new NativeEdgeCases(); c.g = new E(); ((E) V.getVolatile(c)).handleRead(); }
  static void c5() { NativeEdgeCases c = new NativeEdgeCases(); V.weakCompareAndSetPlain(c, (E) null, new E()); c.g.weakCompareAndSet(); }
  static void c6() { E[] a = new E[1]; VA.setVolatile(a, 0, new E()); ((E) VA.get(a, 0)).handleArray(); }
  static void c7() { VS.set(new E()); sg.handleStatic(); }
  static void c8(VarHandle h) { E[] a = new E[1]; h.set(a, 0, new E()); a[0].unknownHandleOnArray(); }
  static void c9() { Object o = V; NativeEdgeCases c = new NativeEdgeCases(); ((VarHandle) o).set(c, new E()); c.g.castHandle(); }
  static void c10() { Object a = new E[] {new E()}, b = new E[1]; System.arraycopy(a, 0, b, 0, 1); ((E[]) b)[0].objectArraycopy(); }
  static void c11() { System.arraycopy(new int[1], 0, new int[1], 0, 1); }
  static void c12() { NativeEdgeCases c = new NativeEdgeCases(); W.set(c, new E()); c.w.controlUnknownClass(); }
  static void c13() { U.getInt(new NativeEdgeCases(), OFF); U.putObject(null, OFF, new E()); V.varType(); U.putObject(new NativeEdgeCases(), OFF2, new E()); V2.set(new NativeEdgeCases(), new E()); }
  static void c14() { B b = new B(); b.e = new E(); b.clone().e.controlOwnClone(); }
  static void c15(boolean f) { VarHandle h = f ? V : V2; h.set(new NativeEdgeCases(), new E()); }
  static void c16() { current = Thread.currentThread(); }
  static void c17() throws Exception { ((E) U.allocateInstance(E.class)).allocateInstance(); }
  public static void main(String[] x) throws Exception { c1(); c2(); c3(); c4(); c5(); c6(); c7(); c8(VA); c9(); c10(); c11(); c12(); c13(); c14(); c15(x.length > 0); c16(); c17(); }
}
