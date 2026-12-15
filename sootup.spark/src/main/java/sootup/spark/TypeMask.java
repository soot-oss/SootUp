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
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import sootup.core.types.Type;

/**
 * The objects that a node of a declared type can hold, as a bit set with the chunks of {@link
 * ObjectSet}. A set is filtered by intersecting its chunks with those of the mask, instead of
 * checking the type of each object.
 *
 * <p>Objects are created while the mask is in use, so a chunk is computed when it is asked for, and
 * completed when objects were added since. The type filter is asked only once per type of objects,
 * as all objects of a type are accepted or none.
 */
final class TypeMask {

  /** The objects and their types. */
  interface Objects {

    /** How many objects the chunk has; their numbers have no gaps */
    int countInChunk(int chunk);

    /** The number of the type of the object; equal types have equal numbers */
    int typeNumberOf(int object);

    /** The type with the given number */
    @NonNull Type type(int number);
  }

  /** A chunk whose objects are all accepted */
  static final long[] FULL = new long[ObjectSet.WORDS];

  static {
    Arrays.fill(FULL, -1L);
  }

  private static final byte ACCEPTED = 1;
  private static final byte REJECTED = 2;

  private final Type declared;
  private final TypeFilter typeFilter;
  private final Objects objects;

  /** Per type of objects: {@link #ACCEPTED}, {@link #REJECTED}, or 0 if not known yet */
  private byte[] verdicts = {};

  /** Per chunk: the accepted objects, or null if there are none so far */
  private long[][] chunks = {};

  /** Per chunk: how many objects have been looked at */
  private int[] seen = {};

  /**
   * Creates a mask without any chunks.
   *
   * @param declared the declared type of the nodes that use the mask
   * @param typeFilter decides which types of objects the declared type accepts
   * @param objects the objects and their types
   */
  TypeMask(@NonNull Type declared, @NonNull TypeFilter typeFilter, @NonNull Objects objects) {
    this.declared = declared;
    this.typeFilter = typeFilter;
    this.objects = objects;
  }

  /**
   * Whether a node of the declared type can hold the object. The answer for the type of the object
   * is stored in {@link #verdicts}, where 0 means that the type filter was not asked yet.
   */
  boolean accepts(int object) {
    int type = objects.typeNumberOf(object);
    if (type >= verdicts.length) {
      verdicts = Arrays.copyOf(verdicts, Math.max(type + 1, verdicts.length * 2));
    }
    if (verdicts[type] == 0) {
      verdicts[type] = typeFilter.canHold(declared, objects.type(type)) ? ACCEPTED : REJECTED;
    }
    return verdicts[type] == ACCEPTED;
  }

  /**
   * The accepted objects of the chunk, or null if there are none. If objects were created in the
   * chunk since the last call, they are checked first. The result must not be changed, and is only
   * valid until more objects are created.
   *
   * @return {@link #FULL} itself if all objects of the chunk are accepted, so that callers can
   *     recognize that nothing needs to be filtered
   */
  long @Nullable [] chunk(int c) {
    if (c >= chunks.length) {
      int length = Math.max(c + 1, chunks.length * 2);
      chunks = Arrays.copyOf(chunks, length);
      seen = Arrays.copyOf(seen, length);
    }
    int count = objects.countInChunk(c);
    if (seen[c] < count) {
      extend(c, count);
    }
    return chunks[c];
  }

  /**
   * Checks the objects of the chunk that have not been looked at yet, and adds the accepted ones.
   *
   * <p>As long as all objects are accepted, the chunk is {@link #FULL}, whose bits are all set,
   * also those of objects that do not exist yet. This does no harm, since no set contains them.
   * When the first object is rejected, the chunk gets its own array, with the bits of all objects
   * before it. If the first object of the chunk is rejected, the array is only created when one is
   * accepted.
   *
   * @param c the chunk
   * @param count the number of objects that the chunk has now
   */
  private void extend(int c, int count) {
    int first = c << ObjectSet.CHUNK_SHIFT;
    for (int i = seen[c]; i < count; i++) {
      if (accepts(first + i)) {
        if (i == 0) {
          chunks[c] = FULL;
        } else if (chunks[c] != FULL) {
          if (chunks[c] == null) {
            chunks[c] = new long[ObjectSet.WORDS];
          }
          chunks[c][i >>> 6] |= 1L << i;
        }
      } else if (chunks[c] == FULL) {
        // the first object that is rejected
        chunks[c] = new long[ObjectSet.WORDS];
        for (int j = 0; j < i; j++) {
          chunks[c][j >>> 6] |= 1L << j;
        }
      }
    }
    seen[c] = count;
  }
}
