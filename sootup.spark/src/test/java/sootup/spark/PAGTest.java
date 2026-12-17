package sootup.spark;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;
import sootup.spark.PAGEdge.EdgeType;

public class PAGTest {

  /** A receiver edge becomes an assignment when the assignment is added as well, not vice versa */
  @Test
  public void receiverEdgeBecomesAnAssignment() {
    PAG pag = new PAG(SparkOptions.defaultOptions());
    assertEquals(PAG.FORWARD, pag.addEdge(0, 1, EdgeType.RECEIVER));
    assertEquals(EdgeType.RECEIVER, pag.edgeType(0, 1));
    assertEquals(0, pag.addEdge(0, 1, EdgeType.RECEIVER));
    assertEquals(PAG.FORWARD, pag.addEdge(0, 1, EdgeType.ASSIGNMENT));
    assertEquals(EdgeType.ASSIGNMENT, pag.edgeType(0, 1));
    assertEquals(0, pag.addEdge(0, 1, EdgeType.RECEIVER));
    assertEquals(EdgeType.ASSIGNMENT, pag.edgeType(0, 1));
    assertNull(pag.edgeType(1, 0));
  }

  /**
   * With simpleEdgesBidirectional, receiver edges are assignments, and all edges are reversed, but
   * only the reverse of an assignment passes on objects
   */
  @Test
  public void onlyReversedAssignmentsPassOnObjects() {
    PAG pag = new PAG(SparkOptions.builder().simpleEdgesBidirectional(true).build());
    assertEquals(PAG.FORWARD | PAG.BACKWARD, pag.addEdge(0, 1, EdgeType.ASSIGNMENT));
    assertEquals(EdgeType.ASSIGNMENT, pag.edgeType(1, 0));
    assertEquals(PAG.FORWARD | PAG.BACKWARD, pag.addEdge(2, 3, EdgeType.RECEIVER));
    assertEquals(EdgeType.ASSIGNMENT, pag.edgeType(3, 2));
    assertEquals(PAG.FORWARD, pag.addEdge(4, 5, EdgeType.LOAD));
    assertEquals(EdgeType.LOAD, pag.edgeType(5, 4));
    assertEquals(0, pag.addEdge(6, 6, EdgeType.ASSIGNMENT));
  }
}
