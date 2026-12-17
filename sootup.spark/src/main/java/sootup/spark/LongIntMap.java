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
 * A hash map from non-negative longs to ints. The keys are pairs of two non-negative ints, see
 * {@link #pair(int, int)}. Unlike a {@code Map<Long, Integer>}, it needs no objects for its
 * entries.
 *
 * <p>It uses open addressing with linear probing: a key is stored in the slot that its hash code
 * determines or, if another key is there, in the next free one. The number of slots is a power of
 * two, and at most two thirds of them are in use, so that searches are short and always end at a
 * free slot. Entries cannot be removed.
 */
final class LongIntMap {

  /** Returned by {@link #get(long)} for a key that is not in the map */
  static final int ABSENT = -1;

  /** Receives the entries of the map. */
  @FunctionalInterface
  interface EntryConsumer {
    /**
     * Receives an entry.
     *
     * @param first the first part of the key
     * @param second the second part of the key
     * @param value the value of the key
     */
    void accept(int first, int second, int value);
  }

  /** Per slot: the key, or -1 if the slot is free */
  private long[] keys;

  /** Per slot: the value of the key */
  private int[] values;

  /** The number of entries */
  private int size;

  /** Creates an empty map. */
  LongIntMap() {
    allocate(16);
  }

  /**
   * Replaces the slots by free ones. A free slot has the key -1, which no pair of non-negative ints
   * is equal to.
   *
   * @param capacity the number of slots, a power of two
   */
  private void allocate(int capacity) {
    keys = new long[capacity];
    Arrays.fill(keys, -1);
    values = new int[capacity];
  }

  /**
   * The key for two non-negative ints: the first one becomes the upper half, the second one the
   * lower half. Different pairs have different keys.
   *
   * @throws IllegalArgumentException if one of them is negative: a negative second int would
   *     overwrite the upper half, and the key could be -1, which marks a free slot
   */
  static long pair(int first, int second) {
    if ((first | second) < 0) {
      throw new IllegalArgumentException("negative part of a key: " + first + ", " + second);
    }
    return ((long) first << 32) | second;
  }

  /** The value of the key, or {@link #ABSENT} if it is not in the map */
  int get(long key) {
    int slot = slotOf(key);
    return keys[slot] == key ? values[slot] : ABSENT;
  }

  /**
   * Adds the entry, unless the key is in the map already. When more than two thirds of the slots
   * are in use afterwards, their number is doubled.
   *
   * @return whether the key is new
   */
  boolean putIfAbsent(long key, int value) {
    int slot = slotOf(key);
    if (keys[slot] == key) {
      return false;
    }
    keys[slot] = key;
    values[slot] = value;
    size++;
    if (size * 3L > keys.length * 2L) {
      grow();
    }
    return true;
  }

  /**
   * Replaces the value of the key if it is {@code expected}.
   *
   * @return whether the value was replaced
   */
  boolean replace(long key, int expected, int value) {
    int slot = slotOf(key);
    if (keys[slot] != key || values[slot] != expected) {
      return false;
    }
    values[slot] = value;
    return true;
  }

  /** Calls the consumer with each entry, whose key is split into its {@link #pair(int, int)} */
  void forEach(EntryConsumer consumer) {
    for (int i = 0; i < keys.length; i++) {
      if (keys[i] != -1) {
        consumer.accept((int) (keys[i] >>> 32), (int) keys[i], values[i]);
      }
    }
  }

  /**
   * The slot of the key, or the free slot where it belongs.
   *
   * <p>The multiplication spreads the bits of the key, as keys often differ only in a few of them.
   * Its upper half, which depends on all bits of the key, determines the slot where the search
   * begins. From there, the search goes on slot by slot, and from the last to the first one, until
   * it finds the key or a free slot.
   */
  private int slotOf(long key) {
    int mask = keys.length - 1;
    long hash = key * 0x9E3779B97F4A7C15L;
    int slot = (int) (hash >>> 32) & mask;
    while (keys[slot] != key && keys[slot] != -1) {
      slot = (slot + 1) & mask;
    }
    return slot;
  }

  /**
   * Doubles the number of slots. As the slot of a key depends on their number, all entries are
   * inserted anew.
   */
  private void grow() {
    long[] oldKeys = keys;
    int[] oldValues = values;
    allocate(oldKeys.length * 2);
    for (int i = 0; i < oldKeys.length; i++) {
      if (oldKeys[i] != -1) {
        int slot = slotOf(oldKeys[i]);
        keys[slot] = oldKeys[i];
        values[slot] = oldValues[i];
      }
    }
  }
}
