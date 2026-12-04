/** The cast to MyJob is narrower than the class that the call of go() names, Job. */
public class DeclaredTypeDispatch {

    interface Job {
        void go();
    }

    static class MyJob implements Job {
        public void go() {
        }
    }

    static class OtherJob implements Job {
        public void go() {
        }
    }

    public static void main(String[] args) {
        Object o = args.length > 0 ? new MyJob() : new OtherJob();
        Job job = (MyJob) o;
        job.go();
    }
}
