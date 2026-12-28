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

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import org.jspecify.annotations.NonNull;

/**
 * Pairs of two non-negative ints as the keys of a map. A pair is encoded as one long, so that the
 * maps, which have up to millions of entries, need no objects for their keys.
 */
final class IntPairs {

  /** What the maps of {@link #newMap()} return for a pair that they do not contain */
  static final int ABSENT = -1;

  private IntPairs() {}

  /** An empty map from pairs to ints, which returns {@link #ABSENT} for pairs without a value */
  static @NonNull Long2IntOpenHashMap newMap() {
    Long2IntOpenHashMap map = new Long2IntOpenHashMap();
    map.defaultReturnValue(ABSENT);
    return map;
  }

  /**
   * The key for two non-negative ints: the first one becomes the upper half, the second one the
   * lower half. Different pairs have different keys.
   *
   * @throws IllegalArgumentException if one of them is negative: a negative second int would
   *     overwrite the upper half
   */
  static long pair(int first, int second) {
    if ((first | second) < 0) {
      throw new IllegalArgumentException("negative part of a pair: " + first + ", " + second);
    }
    return ((long) first << 32) | second;
  }

  /** The first int of the pair */
  static int first(long pair) {
    return (int) (pair >>> 32);
  }

  /** The second int of the pair */
  static int second(long pair) {
    return (int) pair;
  }
}
