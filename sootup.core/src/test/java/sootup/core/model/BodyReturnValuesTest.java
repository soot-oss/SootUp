package sootup.core.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import sootup.core.graph.MutableBlockControlFlowGraph;
import sootup.core.jimple.Jimple;
import sootup.core.jimple.basic.StmtPositionInfo;
import sootup.core.jimple.common.Immediate;
import sootup.core.jimple.common.Local;
import sootup.core.jimple.common.constant.IntConstant;
import sootup.core.jimple.common.ref.JParameterRef;
import sootup.core.jimple.common.stmt.JIdentityStmt;
import sootup.core.jimple.common.stmt.JIfStmt;
import sootup.core.jimple.common.stmt.JReturnStmt;
import sootup.core.jimple.common.stmt.JReturnVoidStmt;
import sootup.core.signatures.MethodSignature;
import sootup.core.signatures.PackageName;
import sootup.core.signatures.SignatureInterner;
import sootup.core.types.ClassType;
import sootup.core.types.PrimitiveType;
import sootup.core.types.Type;
import sootup.core.types.VoidType;

public class BodyReturnValuesTest {

  private static final StmtPositionInfo POS = StmtPositionInfo.getNoStmtPositionInfo();

  private final ClassType classType =
      new ClassType() {
        @Override
        public String getFullyQualifiedName() {
          return "a.Test";
        }

        @Override
        public String getClassName() {
          return "Test";
        }

        @Override
        public PackageName getPackageName() {
          return SignatureInterner.getPackageName("a");
        }
      };

  private final Local p0 = Jimple.newLocal("p0", PrimitiveType.getInt());
  private final JIdentityStmt p0Stmt =
      new JIdentityStmt(p0, new JParameterRef(PrimitiveType.getInt(), 0), POS);

  private Body build(MutableBlockControlFlowGraph graph, Type returnType) {
    MethodSignature signature =
        SignatureInterner.getMethodSignature(
            classType,
            SignatureInterner.getMethodSubSignature(
                "m", returnType, Collections.singletonList(PrimitiveType.getInt())));
    return Body.builder(graph).setMethodSignature(signature).setLocals(Set.of(p0)).build();
  }

  @Test
  public void returnValuesAreTheOperandsOfAllReturnStmts() {
    // if p0 == 0 goto return 2; return p0
    MutableBlockControlFlowGraph graph = new MutableBlockControlFlowGraph();
    JIfStmt branch = Jimple.newIfStmt(Jimple.newEqExpr(p0, IntConstant.getInstance(0)), POS);
    JReturnStmt returnLocal = Jimple.newReturnStmt(p0, POS);
    JReturnStmt returnConstant = Jimple.newReturnStmt(IntConstant.getInstance(2), POS);
    graph.setStartingStmt(p0Stmt);
    graph.putEdge(p0Stmt, branch);
    graph.putEdge(branch, JIfStmt.FALSE_BRANCH_IDX, returnLocal);
    graph.putEdge(branch, JIfStmt.TRUE_BRANCH_IDX, returnConstant);

    Set<Immediate> values =
        build(graph, PrimitiveType.getInt()).getReturnValues().collect(Collectors.toSet());

    assertEquals(Set.of(p0, IntConstant.getInstance(2)), values);
  }

  @Test
  public void voidBodyReturnsNoValues() {
    MutableBlockControlFlowGraph graph = new MutableBlockControlFlowGraph();
    graph.setStartingStmt(p0Stmt);
    graph.putEdge(p0Stmt, new JReturnVoidStmt(POS));

    assertTrue(build(graph, VoidType.getInstance()).getReturnValues().findAny().isEmpty());
  }
}
