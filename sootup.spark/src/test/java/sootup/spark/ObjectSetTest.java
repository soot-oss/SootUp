package sootup.spark;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

public class ObjectSetTest {

  /** A set with the objects */
  private static ObjectSet of(int... objects) {
    ObjectSet set = new ObjectSet();
    for (int o : objects) {
      set.add(o);
    }
    return set;
  }

  /** The objects of the set, as {@link ObjectSet#next} finds them */
  private static TreeSet<Integer> elements(ObjectSet set) {
    TreeSet<Integer> elements = new TreeSet<>();
    for (int o = set.next(0); o >= 0; o = set.next(o + 1)) {
      elements.add(o);
    }
    return elements;
  }

  /** The result and the third argument of addAll tell what is new, which drives the solver. */
  @Test
  public void addAllReportsOnlyNewObjects() {
    ObjectSet set = of(1, 70, 5000);
    ObjectSet added = new ObjectSet();
    assertTrue(set.addAll(of(1, 71, 5000, 9000), TypeMask.ALL, added));
    assertEquals(new TreeSet<>(List.of(71, 9000)), elements(added));
    assertEquals(new TreeSet<>(List.of(1, 70, 71, 5000, 9000)), elements(set));
    assertFalse(set.addAll(of(70, 71), TypeMask.ALL, added));
  }

  /** Sets that share a chunk stay independent: a change must copy the chunk first. */
  @Test
  public void changingASetDoesNotChangeTheSetsItSharesWith() {
    ObjectSet source = of(1, 2);
    ObjectSet target = new ObjectSet();
    target.addAll(source, TypeMask.ALL, new ObjectSet());
    ObjectSet copy = target.copy();
    source.add(3);
    target.add(4);
    copy.add(5);
    assertEquals(new TreeSet<>(List.of(1, 2, 3)), elements(source));
    assertEquals(new TreeSet<>(List.of(1, 2, 4)), elements(target));
    assertEquals(new TreeSet<>(List.of(1, 2, 5)), elements(copy));
  }

  /** The table finds a chunk by its contents, also after it has grown. */
  @Test
  public void equalChunksHaveOneRepresentative() {
    ChunkTable table = new ChunkTable();
    long[][] chunks = new long[3000][ObjectSet.WORDS];
    for (int i = 0; i < chunks.length; i++) {
      chunks[i][i % ObjectSet.WORDS] = i + 1;
      assertSame(chunks[i], table.representative(chunks[i]));
    }
    for (long[] chunk : chunks) {
      assertSame(chunk, table.representative(chunk.clone()));
    }
  }

  /** Applies random operations to several sets that share chunks, and to ordinary sets. */
  @Test
  public void behavesLikeASet() {
    Random random = new Random(42);
    ObjectSet[] sets = new ObjectSet[8];
    List<TreeSet<Integer>> expected = new ArrayList<>();
    for (int i = 0; i < sets.length; i++) {
      sets[i] = new ObjectSet();
      expected.add(new TreeSet<>());
    }
    for (int step = 0; step < 5000; step++) {
      int a = random.nextInt(sets.length);
      int b = random.nextInt(sets.length);
      switch (random.nextInt(9)) {
        case 0 -> {
          ObjectSet added = new ObjectSet();
          TreeSet<Integer> fresh = new TreeSet<>(expected.get(b));
          fresh.removeAll(expected.get(a));
          assertEquals(!fresh.isEmpty(), sets[a].addAll(sets[b], TypeMask.ALL, added));
          assertEquals(fresh, elements(added));
          expected.get(a).addAll(fresh);
        }
        case 1 -> {
          sets[a] = sets[b].copy();
          expected.set(a, new TreeSet<>(expected.get(b)));
        }
        case 2 -> {
          ObjectSet rest = sets[a].minus(sets[b]);
          expected.get(a).removeAll(new TreeSet<>(expected.get(b)));
          sets[a] = rest;
        }
        case 3 -> {
          ChunkTable table = new ChunkTable();
          for (ObjectSet set : sets) {
            set.shareEqualChunks(table);
          }
        }
        default -> {
          int object = random.nextInt(5 * ObjectSet.CHUNK_SIZE);
          assertEquals(expected.get(a).add(object), sets[a].add(object));
        }
      }
      assertEquals(expected.get(a), elements(sets[a]));
      assertEquals(expected.get(a).size(), sets[a].size());
      assertEquals(expected.get(a).isEmpty(), sets[a].isEmpty());
      boolean common = expected.get(a).stream().anyMatch(expected.get(b)::contains);
      assertEquals(common, sets[a].intersects(sets[b]));
    }
  }
}
