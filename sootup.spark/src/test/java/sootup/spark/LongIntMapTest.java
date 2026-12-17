package sootup.spark;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

public class LongIntMapTest {

  /** Behaves like a map from pairs to ints, also while it grows */
  @Test
  public void behavesLikeAMap() {
    LongIntMap map = new LongIntMap();
    Map<Long, Integer> expected = new HashMap<>();
    Random random = new Random(1);
    for (int i = 0; i < 20_000; i++) {
      long key = LongIntMap.pair(random.nextInt(500), random.nextInt(500));
      int value = random.nextInt(10);
      assertEquals(expected.putIfAbsent(key, value) == null, map.putIfAbsent(key, value));
    }
    for (Map.Entry<Long, Integer> entry : expected.entrySet()) {
      assertEquals(entry.getValue(), map.get(entry.getKey()));
    }
    assertEquals(LongIntMap.ABSENT, map.get(LongIntMap.pair(500, 500)));
    Map<Long, Integer> visited = new HashMap<>();
    map.forEach((first, second, value) -> visited.put(LongIntMap.pair(first, second), value));
    assertEquals(expected, visited);
  }

  /** The value is only replaced if it is the expected one */
  @Test
  public void replacesOnlyTheExpectedValue() {
    LongIntMap map = new LongIntMap();
    long key = LongIntMap.pair(3, 4);
    assertFalse(map.replace(key, 1, 0));
    map.putIfAbsent(key, 1);
    assertFalse(map.replace(key, 2, 0));
    assertTrue(map.replace(key, 1, 0));
    assertEquals(0, map.get(key));
  }

  /** The parts of a key must not be negative, as a negative second part changes the first one */
  @Test
  public void rejectsNegativeParts() {
    assertThrows(IllegalArgumentException.class, () -> LongIntMap.pair(-1, 0));
    assertThrows(IllegalArgumentException.class, () -> LongIntMap.pair(0, -1));
    assertEquals((1L << 32) | Integer.MAX_VALUE, LongIntMap.pair(1, Integer.MAX_VALUE));
  }
}
