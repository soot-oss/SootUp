package sootup.spark;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

public class IntPairsTest {

  /** The parts of a pair can be read again, up to the largest int */
  @Test
  public void pairHasBothParts() {
    int[] parts = {0, 1, 500, Integer.MAX_VALUE};
    for (int first : parts) {
      for (int second : parts) {
        long pair = IntPairs.pair(first, second);
        assertEquals(first, IntPairs.first(pair));
        assertEquals(second, IntPairs.second(pair));
      }
    }
  }

  /** The parts must not be negative, as a negative second part changes the first one */
  @Test
  public void rejectsNegativeParts() {
    assertThrows(IllegalArgumentException.class, () -> IntPairs.pair(-1, 0));
    assertThrows(IllegalArgumentException.class, () -> IntPairs.pair(0, -1));
  }

  /** A pair without a value is not mistaken for one with the value 0 */
  @Test
  public void mapTellsAbsentPairs() {
    var map = IntPairs.newMap();
    assertEquals(IntPairs.ABSENT, map.get(IntPairs.pair(0, 0)));
    map.putIfAbsent(IntPairs.pair(0, 0), 0);
    assertEquals(0, map.get(IntPairs.pair(0, 0)));
  }
}
