`refl.log` recorded, not hand-written: each `tfx.*` main run under the TamiFlex Play-Out agent
from https://github.com/secure-software-engineering/tamiflex/pull/15 (xaerru/tamiflex@83d0b1b, JDK 21 port).

    ant -f PlayOutAgent/build.xml agent-jar            # JAVA_HOME = JDK 21
    javac -g --release 8 -d binary source/tfx/*.java
    java -javaagent:poa-trunk.jar=out-X -cp binary tfx.X   # per program
    cat out-*/refl.log | sort -u > refl.log

JDK-internal entries kept on purpose (parser robustness). Editing sources shifts line numbers -> re-record.

The `MethodHandle.invoke` entries (`tfx.HandleInvoke`) were recorded with
https://github.com/secure-software-engineering/tamiflex/pull/44, and only these were added to the log.
