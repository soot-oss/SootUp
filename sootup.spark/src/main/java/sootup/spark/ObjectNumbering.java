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

import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.NonNull;
import sootup.core.types.Type;

/**
 * Numbers the abstract objects, and their types. An object's number is its position in the bit set
 * of an {@link ObjectSet}; equal types have equal numbers, so that type masks and the dispatch of
 * calls can use arrays and integer keys instead of comparing types.
 */
final class ObjectNumbering {

  /** The initial length of the array of the types of the objects */
  private static final int INITIAL_CAPACITY = 1024;

  /** The types by their number */
  private final List<Type> types = new ArrayList<>();

  private final Map<Type, Integer> typeNumbers = new HashMap<>();

  /** The number of the type of each object */
  private int[] typeOfObject = new int[INITIAL_CAPACITY];

  /** Per chunk of {@link ObjectSet}, the number of objects in it */
  private final IntArrayList chunkSizes = new IntArrayList();

  /** The number that the next object gets that is not grouped with the strings */
  private int nextObject = 0;

  /** The number that the next object gets that is grouped with the strings */
  private int nextString = 0;

  /**
   * Creates an object.
   *
   * <p>Its number decides which chunk of an {@link ObjectSet} it is in. Strings get their own
   * chunks, since they are many and often occur together, which makes it more likely that sets can
   * share the chunks. Hence there are two sequences of numbers, one for strings and one for all
   * other objects. Each continues in its current chunk. When that is full, it takes the next chunk
   * that neither of them uses. In each chunk, the numbers have no gaps, on which {@link TypeMask}
   * relies.
   *
   * @param type the type of the object
   * @param isString whether the object is grouped with the strings
   * @return the number of the object
   */
  int newObject(@NonNull Type type, boolean isString) {
    int next = isString ? nextString : nextObject;
    if ((next & (ObjectSet.CHUNK_SIZE - 1)) == 0) {
      next = chunkSizes.size() << ObjectSet.CHUNK_SHIFT;
      chunkSizes.add(0);
    }
    if (isString) {
      nextString = next + 1;
    } else {
      nextObject = next + 1;
    }
    if (next >= typeOfObject.length) {
      typeOfObject = Arrays.copyOf(typeOfObject, Math.max(next + 1, typeOfObject.length * 2));
    }
    typeOfObject[next] =
        typeNumbers.computeIfAbsent(
            type,
            t -> {
              types.add(t);
              return types.size() - 1;
            });
    int chunk = next >>> ObjectSet.CHUNK_SHIFT;
    chunkSizes.set(chunk, chunkSizes.getInt(chunk) + 1);
    return next;
  }

  /** The number of the type of the object; equal types have equal numbers */
  int typeNumberOf(int object) {
    return typeOfObject[object];
  }

  /** The type of the object */
  @NonNull Type typeOf(int object) {
    return types.get(typeOfObject[object]);
  }

  /** The type with the given number, see {@link #typeNumberOf} */
  @NonNull Type type(int number) {
    return types.get(number);
  }

  /**
   * The number of objects that were created in the chunk so far. A type mask compares it with the
   * number of objects it has looked at, to find out whether it must be completed.
   */
  int countInChunk(int chunk) {
    return chunkSizes.getInt(chunk);
  }
}
