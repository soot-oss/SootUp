package sootup.spark;

/*-
 * #%L
 * SootUp
 * %%
 * Copyright (C) 2002-2026 Ondrej Lhotak, Kadiray Karakaya and others
 * %%
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as
 * published by the Free Software Foundation, either version 2.1 of the
 * License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Lesser Public License for more details.
 *
 * You should have received a copy of the GNU General Lesser Public
 * License along with this program.  If not, see
 * <http://www.gnu.org/licenses/lgpl-2.1.html>.
 * #L%
 */

import java.util.Arrays;

/**
 * Finds equal chunks of {@link ObjectSet}s, so that the sets can share them. Sets get equal chunks
 * independently of each other e.g. when the same objects pass the type masks of several nodes.
 *
 * <p>It is a hash set of chunks, which are compared by their contents, with open addressing and
 * linear probing: a chunk is stored in the slot that its hash code determines or, if another chunk
 * is there, in the next free one. The number of slots is a power of two, and at most half of them
 * are in use.
 *
 * <p>The chunks in the table must not change while it is in use.
 */
final class ChunkTable {

  /** Open addressing; null for a free slot */
  private long[][] slots = new long[1 << 10][];

  /** The number of chunks in the table */
  private int size = 0;

  /**
   * The chunk that stands for all chunks with the same objects: the first one that was given. If
   * there is no equal chunk in the table, the given one is added and returned.
   */
  long[] representative(long[] chunk) {
    if (size * 2 >= slots.length) {
      grow();
    }
    int slot = slotOf(chunk);
    if (slots[slot] == null) {
      slots[slot] = chunk;
      size++;
    }
    return slots[slot];
  }

  /**
   * Doubles the number of slots. As the slot of a chunk depends on their number, all chunks are
   * inserted anew.
   */
  private void grow() {
    long[][] old = slots;
    slots = new long[old.length * 2][];
    for (long[] chunk : old) {
      if (chunk != null) {
        slots[slotOf(chunk)] = chunk;
      }
    }
  }

  /**
   * The slot with the chunk or an equal one, or the free slot where it belongs.
   *
   * <p>The hash code is computed from all words of the chunk. From the slot it determines, the
   * search goes on slot by slot. It compares the references first, because the same chunk is often
   * looked up many times, and the contents only if they differ.
   */
  private int slotOf(long[] chunk) {
    long hash = 0;
    for (long word : chunk) {
      // spreads the bits: the words of a chunk often differ in few of them
      hash = (hash ^ word) * 0x9E3779B97F4A7C15L;
      hash ^= hash >>> 32;
    }
    int slot = (int) hash & (slots.length - 1);
    while (slots[slot] != null && slots[slot] != chunk && !Arrays.equals(slots[slot], chunk)) {
      slot = (slot + 1) & (slots.length - 1);
    }
    return slot;
  }
}
