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
import java.util.HashMap;
import java.util.Map;

/**
 * Finds equal chunks of {@link ObjectSet}s, so that the sets can share them. Sets get equal chunks
 * independently of each other e.g. when the same objects pass the type masks of several nodes.
 *
 * <p>The chunks are compared by their contents. They must not change while the table is in use; a
 * table is only used for one search for equal chunks.
 */
final class ChunkTable {

  /** A chunk that is compared by its contents */
  private record Chunk(long[] words) {

    @Override
    public boolean equals(Object o) {
      return o instanceof Chunk other && Arrays.equals(words, other.words);
    }

    @Override
    public int hashCode() {
      return Arrays.hashCode(words);
    }
  }

  private final Map<Chunk, long[]> table = new HashMap<>();

  /** The first chunk that was asked for with these contents: the chunk itself, if it is new */
  long[] representative(long[] chunk) {
    return table.computeIfAbsent(new Chunk(chunk), Chunk::words);
  }
}
