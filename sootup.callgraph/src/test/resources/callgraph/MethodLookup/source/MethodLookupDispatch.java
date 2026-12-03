package ml;

import java.util.concurrent.Executor;

/** Receivers for MethodLookupTest: binary/ml/Missing.class is deleted after compiling */
public class MethodLookupDispatch {}

/** Declares execute(Runnable) but is no Executor */
class B {
  public void execute(Runnable r) {
    r.run();
  }
}

/** An Executor whose execute(Runnable) is inherited from B */
class C extends B implements Executor {}

/** Has an execute(Runnable) of its own, unrelated to Executor */
class Unrelated {
  public void execute(Runnable r) {}
}

/** Not in the view: its class file is deleted */
abstract class Missing implements Executor {}

/** An Executor through a superclass that is not in the view */
class Orphan extends Missing {
  public void execute(Runnable r) {}
}
