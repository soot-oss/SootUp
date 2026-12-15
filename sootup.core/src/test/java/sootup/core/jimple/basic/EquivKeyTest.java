package sootup.core.jimple.basic;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import sootup.core.jimple.Jimple;
import sootup.core.jimple.common.Immediate;
import sootup.core.jimple.common.Local;
import sootup.core.jimple.common.constant.NullConstant;
import sootup.core.jimple.common.expr.JVirtualInvokeExpr;
import sootup.core.signatures.MethodSignature;
import sootup.core.signatures.PackageName;
import sootup.core.signatures.SignatureInterner;
import sootup.core.types.ClassType;
import sootup.core.types.VoidType;

public class EquivKeyTest {

  private final ClassType classType =
      new ClassType() {
        @Override
        public String getFullyQualifiedName() {
          return "a.Task";
        }

        @Override
        public String getClassName() {
          return "Task";
        }

        @Override
        public PackageName getPackageName() {
          return SignatureInterner.getPackageName("a");
        }
      };

  private final MethodSignature run =
      SignatureInterner.getMethodSignature(
          classType,
          SignatureInterner.getMethodSubSignature(
              "run", VoidType.getInstance(), Collections.singletonList(classType)));

  private JVirtualInvokeExpr invoke(Local base, Immediate arg) {
    return Jimple.newVirtualInvokeExpr(base, run, List.of(arg));
  }

  @Test
  public void equivalentValuesAreTheSameKey() {
    Local task = Jimple.newLocal("task", classType);
    Local other = Jimple.newLocal("other", classType);
    JVirtualInvokeExpr first = invoke(task, NullConstant.getInstance());
    JVirtualInvokeExpr second = invoke(task, NullConstant.getInstance());

    // different objects with the same base, method and arguments
    assertEquals(new EquivKey<>(first), new EquivKey<>(second));
    assertEquals(new EquivKey<>(first).hashCode(), new EquivKey<>(second).hashCode());
    Set<EquivKey<JVirtualInvokeExpr>> keys = new HashSet<>();
    keys.add(new EquivKey<>(first));
    keys.add(new EquivKey<>(second));
    assertEquals(1, keys.size());

    assertNotEquals(
        new EquivKey<>(first), new EquivKey<>(invoke(other, NullConstant.getInstance())));
    assertNotEquals(new EquivKey<>(first), new EquivKey<>(invoke(task, task)));
  }
}
