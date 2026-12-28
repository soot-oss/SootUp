import java.util.*; import java.util.concurrent.*; import java.util.concurrent.atomic.*; import java.lang.invoke.*;
/** Each method passes an object through the JDK and calls a method of its own on the result. */
public class NativeFlows implements Cloneable {
  static class A { void hashMap() {} void concurrentHashMap() {} void atomicReference() {} void fieldUpdater() {} void varHandle() {} void concurrentQueue() {} void arraycopy() {} void growingList() {} void arrayClone() {} void objectClone() {} void atomicArray() {} void copyOnWrite() {} void threadLocal() {} void skipList() {} void completable() {} void weakRef() {} void blockingQueue() {} void stream() {} void computeIfAbsent() {} void executor() {} void unsafe() {} void controlNeverStored() {} }
  volatile A f; static final AtomicReferenceFieldUpdater<NativeFlows, A> U = AtomicReferenceFieldUpdater.newUpdater(NativeFlows.class, A.class, "f");
  volatile A g; static final VarHandle V; A h;
  static { try { V = MethodHandles.lookup().findVarHandle(NativeFlows.class, "g", A.class); } catch (Exception e) { throw new Error(e); } }
  static void m1() { Map<String, A> m = new HashMap<>(); m.put("a", new A()); m.get("a").hashMap(); }
  static void m2() { Map<String, A> m = new ConcurrentHashMap<>(); m.put("a", new A()); m.get("a").concurrentHashMap(); }
  static void m3() { AtomicReference<A> r = new AtomicReference<>(); r.compareAndSet(null, new A()); r.get().atomicReference(); }
  static void m4() { NativeFlows c = new NativeFlows(); U.compareAndSet(c, null, new A()); c.f.fieldUpdater(); }
  static void m5() { NativeFlows c = new NativeFlows(); V.compareAndSet(c, (A) null, new A()); c.g.varHandle(); }
  static void m6() { Queue<A> q = new ConcurrentLinkedQueue<>(); q.add(new A()); q.poll().concurrentQueue(); }
  static void m7() { Object[] a = {new A()}, b = new Object[1]; System.arraycopy(a, 0, b, 0, 1); ((A) b[0]).arraycopy(); }
  static void m8() { List<A> l = new ArrayList<>(0); l.add(new A()); l.get(0).growingList(); }
  static void m9() { A[] a = {new A()}; a.clone()[0].arrayClone(); }
  static void m10() throws Exception { NativeFlows c = new NativeFlows(); c.h = new A(); ((NativeFlows) c.clone()).h.objectClone(); }
  static void m11() { AtomicReferenceArray<A> a = new AtomicReferenceArray<>(1); a.set(0, new A()); a.get(0).atomicArray(); }
  static void m12() { List<A> l = new CopyOnWriteArrayList<>(); l.add(new A()); l.get(0).copyOnWrite(); }
  static void m13() { ThreadLocal<A> t = new ThreadLocal<>(); t.set(new A()); t.get().threadLocal(); }
  static void m14() { Map<String, A> m = new ConcurrentSkipListMap<>(); m.put("a", new A()); m.get("a").skipList(); }
  static void m15() throws Exception { CompletableFuture<A> c = new CompletableFuture<>(); c.complete(new A()); c.get().completable(); }
  static void m16() { A a = new A(); new java.lang.ref.WeakReference<>(a).get().weakRef(); }
  static void m17() throws Exception { BlockingQueue<A> q = new LinkedBlockingQueue<>(); q.put(new A()); q.take().blockingQueue(); }
  static void m18() { List.of(new A()).stream().map(x -> x).findFirst().get().stream(); }
  static void m19() { Map<String, A> m = new ConcurrentHashMap<>(); m.computeIfAbsent("a", k -> new A()).computeIfAbsent(); }
  volatile A u; static final sun.misc.Unsafe UNSAFE; static final long OFFSET;
  static { try { java.lang.reflect.Field t = sun.misc.Unsafe.class.getDeclaredField("theUnsafe"); t.setAccessible(true); UNSAFE = (sun.misc.Unsafe) t.get(null); OFFSET = UNSAFE.objectFieldOffset(NativeFlows.class.getDeclaredField("u")); } catch (Exception e) { throw new Error(e); } }
  static void m22() { NativeFlows c = new NativeFlows(); UNSAFE.putObject(c, OFFSET, new A()); c.u.unsafe(); }
  A never; static void m21() { NativeFlows c = new NativeFlows(); if (c.never != null) c.never.controlNeverStored(); }
  static void m20() throws Exception { ExecutorService s = Executors.newFixedThreadPool(1); s.submit(() -> new A()).get().executor(); s.shutdown(); }
  public static void main(String[] x) throws Exception { m1(); m2(); m3(); m4(); m5(); m6(); m7(); m8(); m9(); m10(); m11(); m12(); m13(); m14(); m15(); m16(); m17(); m18(); m19(); m20(); m21(); m22(); }
}
