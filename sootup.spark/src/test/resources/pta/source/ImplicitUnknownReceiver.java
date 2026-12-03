/** Implicit calls whose receivers no analyzed code allocates, or allocates only later. */
public class ImplicitUnknownReceiver {

    interface Job {
        void work();
    }

    static class Unknown implements Job {
        public void work() {
        }
    }

    static class Dropped implements Job {
        public void work() {
        }
    }

    /** A rule of the test says that submit(Job) calls work() on the job */
    static class Pool {
        public void submit(Job job) {
        }
    }

    /** Drops its jobs */
    static class DroppingPool extends Pool {
        @Override
        public void submit(Job job) {
        }
    }

    /** No allocation reaches the pool that native code returns */
    static native Pool nativePool();

    /** The pool reaches the call only through the parameter */
    static void submitTo(Pool pool) {
        pool.submit(new Dropped());
    }

    public static void main(String[] args) {
        nativePool().submit(new Unknown());
        submitTo(new DroppingPool());
    }
}
