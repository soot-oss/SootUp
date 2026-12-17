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
import org.jspecify.annotations.Nullable;

/**
 * A set of abstract objects, which are numbered. It is a bit set that is split into chunks of
 * {@link #CHUNK_SIZE} objects. Chunks without objects take no memory, and sets with the same
 * objects in a chunk can share it: most points-to sets are copies of, or contain, other points-to
 * sets. Sharing saves memory, but no measurable time. A shared chunk is copied before it is
 * changed.
 *
 * <p>Why not a library: in trials on DaCapo programs with library code, the solver was 2.1 to 3.6
 * times slower with RoaringBitmap or {@link java.util.BitSet} instead, and its result took 1.6 to
 * 4.9 times as much memory.
 */
final class ObjectSet {

  /** By how many bits the number of an object is shifted to get its chunk */
  static final int CHUNK_SHIFT = 10;

  /** The number of objects in a chunk */
  static final int CHUNK_SIZE = 1 << CHUNK_SHIFT;

  /** The number of words in the bit set of a chunk */
  static final int WORDS = CHUNK_SIZE / Long.SIZE;

  private static final long[][] NO_CHUNKS = {};

  /** The chunks; null for a chunk without objects */
  private long[][] chunks = NO_CHUNKS;

  /** Per chunk, one bit: whether no other set shares it, so that it may be changed */
  private long[] owned = {};

  /** The index of the chunk that contains the object: the upper bits of its number */
  private static int chunkOf(int object) {
    return object >>> CHUNK_SHIFT;
  }

  /**
   * The index of the word, within its chunk, that contains the object. The lowest six bits of the
   * number select the bit in that word; shifts of a long ignore the higher bits of the shift
   * distance, so {@code 1L << object} is the mask of that bit.
   */
  private static int wordOf(int object) {
    return (object & (CHUNK_SIZE - 1)) >>> 6;
  }

  /**
   * Whether there are no objects. A chunk is only created to add an object to it, and objects are
   * never removed, so the set is empty if it has no chunk.
   */
  boolean isEmpty() {
    for (long[] chunk : chunks) {
      if (chunk != null) {
        return false;
      }
    }
    return true;
  }

  /** The number of objects. They are counted at each call. */
  int size() {
    int size = 0;
    for (long[] chunk : chunks) {
      if (chunk != null) {
        for (long word : chunk) {
          size += Long.bitCount(word);
        }
      }
    }
    return size;
  }

  /** Whether the object is in the set */
  boolean contains(int object) {
    int c = chunkOf(object);
    return c < chunks.length
        && chunks[c] != null
        && (chunks[c][wordOf(object)] & (1L << object)) != 0;
  }

  /**
   * The smallest object in the set that is not smaller than {@code from}, or -1. It allows to
   * iterate over the set:
   *
   * <pre>{@code
   * for (int o = set.next(0); o >= 0; o = set.next(o + 1))
   * }</pre>
   *
   * <p>In the word of {@code from}, the bits of smaller objects are masked out, for which {@code
   * first} has the bits from that of {@code from} on. All later words are searched completely, from
   * bit 0. Chunks without objects are skipped.
   */
  int next(int from) {
    int c = chunkOf(from);
    int w = wordOf(from);
    long first = -1L << from;
    for (; c < chunks.length; c++) {
      long[] chunk = chunks[c];
      if (chunk != null) {
        for (; w < WORDS; w++) {
          long word = chunk[w] & first;
          if (word != 0) {
            return (c << CHUNK_SHIFT) + (w << 6) + Long.numberOfTrailingZeros(word);
          }
          first = -1L;
        }
      }
      first = -1L;
      w = 0;
    }
    return -1;
  }

  /**
   * Adds the object. The chunk is created if there is none, and copied before the change if other
   * sets share it.
   *
   * @return whether the object is new in this set
   */
  boolean add(int object) {
    int c = chunkOf(object);
    ensureChunks(c + 1);
    long bit = 1L << object;
    int w = wordOf(object);
    if (chunks[c] == null) {
      chunks[c] = new long[WORDS];
      setOwned(c);
    } else if ((chunks[c][w] & bit) != 0) {
      return false;
    } else if (!isOwned(c)) {
      chunks[c] = chunks[c].clone();
      setOwned(c);
    }
    chunks[c][w] |= bit;
    return true;
  }

  /**
   * Adds the objects of {@code source} that are in {@code mask}, chunk by chunk. A chunk that both
   * sets share already contains nothing new, so that comparing the references suffices.
   *
   * @param mask the objects that this set can hold; {@link TypeMask#ALL} if it can hold all
   * @param added receives the objects that are new in this set
   * @return whether there are new objects
   */
  boolean addAll(ObjectSet source, TypeMask mask, ObjectSet added) {
    boolean changed = false;
    long[][] from = source.chunks;
    for (int c = 0; c < from.length; c++) {
      long[] s = from[c];
      if (s == null || (c < chunks.length && chunks[c] == s)) {
        continue;
      }
      changed |=
          mask == TypeMask.ALL
              ? addChunk(source, c, added)
              : addMaskedChunk(source, mask, c, added);
    }
    return changed;
  }

  /**
   * Adds all objects of a chunk of {@code source}. Wherever possible, the sets share the chunk
   * afterwards:
   *
   * <ul>
   *   <li>If this set has no objects in the chunk, it shares that of the source, and all of its
   *       objects are new.
   *   <li>Otherwise, {@code fresh} gets the objects that only the source has, and {@code missing}
   *       those that only this set has; only whether there are any matters. If nothing is missing,
   *       the source has all objects of this set, so this set can share its chunk as well. If
   *       nothing is fresh either, the chunks are equal, and sharing just saves memory and later
   *       comparisons.
   *   <li>If each has objects that the other lacks, the fresh ones are added to the own chunk.
   * </ul>
   *
   * @param c a chunk in which the source has objects
   * @return whether there are new objects, which were added to {@code added}
   */
  private boolean addChunk(ObjectSet source, int c, ObjectSet added) {
    long[] s = source.chunks[c];
    ensureChunks(source.chunks.length);
    long[] t = chunks[c];
    if (t == null) {
      share(source, c);
      added.addChunkWithoutResult(source, c);
      return true;
    }
    long fresh = 0;
    long missing = 0;
    for (int w = 0; w < WORDS; w++) {
      fresh |= s[w] & ~t[w];
      missing |= t[w] & ~s[w];
    }
    if (fresh == 0) {
      if (missing == 0) {
        // equal: share the chunk from now on
        share(source, c);
      }
      return false;
    }
    added.addDifference(s, TypeMask.FULL, t, c);
    if (missing == 0) {
      share(source, c);
    } else {
      long[] target = writable(c);
      for (int w = 0; w < WORDS; w++) {
        target[w] |= s[w];
      }
    }
    return true;
  }

  /**
   * Adds the objects of a chunk of {@code source} that are in the mask.
   *
   * <p>First, this checks whether the set has all objects of the source already, which is the most
   * frequent case and does not need the mask. If the mask accepts no object of the chunk, nothing
   * is to be done, and if it accepts all, {@link #addChunk} can try to share the chunk. Otherwise,
   * the accepted objects are added one word at a time. The own chunk is only created or copied
   * after it is clear that there are new objects.
   *
   * @param c a chunk in which the source has objects
   * @return whether there are new objects, which were added to {@code added}
   */
  private boolean addMaskedChunk(ObjectSet source, TypeMask mask, int c, ObjectSet added) {
    long[] s = source.chunks[c];
    long[] t = c < chunks.length ? chunks[c] : null;
    if (t != null && containsAll(t, s)) {
      return false; // no need for the mask
    }
    long[] m = mask.chunk(c);
    if (m == null) {
      return false;
    }
    if (m == TypeMask.FULL) {
      return addChunk(source, c, added);
    }
    long fresh = 0;
    for (int w = 0; w < WORDS; w++) {
      fresh |= s[w] & m[w] & (t == null ? -1L : ~t[w]);
    }
    if (fresh == 0) {
      return false;
    }
    ensureChunks(c + 1);
    added.addDifference(s, m, t, c);
    long[] target = writable(c);
    for (int w = 0; w < WORDS; w++) {
      target[w] |= s[w] & m[w];
    }
    return true;
  }

  /** Whether the chunk {@code t} has all objects of the chunk {@code s} */
  private static boolean containsAll(long[] t, long[] s) {
    for (int w = 0; w < WORDS; w++) {
      if ((s[w] & ~t[w]) != 0) {
        return false;
      }
    }
    return true;
  }

  /**
   * Adds to the chunk {@code c} the objects of {@code s} that are in {@code m}, but not in {@code
   * t}.
   *
   * @param s the words of a chunk
   * @param m the words of a mask; {@link TypeMask#FULL} for no restriction
   * @param t the words of a chunk, or null for one without objects
   */
  private void addDifference(long[] s, long[] m, long @Nullable [] t, int c) {
    ensureChunks(c + 1);
    long[] target = writable(c);
    for (int w = 0; w < WORDS; w++) {
      target[w] |= s[w] & m[w] & (t == null ? -1L : ~t[w]);
    }
  }

  /**
   * Adds all objects of a chunk of {@code source}, like {@link #addChunk}, but without finding out
   * which of them are new. The chunk is shared if this set has no objects in it.
   */
  private void addChunkWithoutResult(ObjectSet source, int c) {
    ensureChunks(source.chunks.length);
    if (chunks[c] == null) {
      share(source, c);
    } else if (chunks[c] != source.chunks[c]) {
      addDifference(source.chunks[c], TypeMask.FULL, null, c);
    }
  }

  /** Adds all objects of {@code source} */
  void addAll(ObjectSet source) {
    for (int c = 0; c < source.chunks.length; c++) {
      if (source.chunks[c] != null) {
        addChunkWithoutResult(source, c);
      }
    }
  }

  /**
   * The objects of this set that are not in {@code other}, as a new set. Chunks that both sets
   * share are skipped, as nothing of them remains. For the others, it is first checked whether
   * anything remains, so that the result has no chunks without objects, on which {@link #isEmpty()}
   * relies.
   */
  ObjectSet minus(ObjectSet other) {
    ObjectSet result = new ObjectSet();
    for (int c = 0; c < chunks.length; c++) {
      long[] s = chunks[c];
      long[] t = c < other.chunks.length ? other.chunks[c] : null;
      if (s == null || s == t) {
        continue;
      }
      long rest = 0;
      for (int w = 0; w < WORDS; w++) {
        rest |= s[w] & (t == null ? -1L : ~t[w]);
      }
      if (rest != 0) {
        result.addDifference(s, TypeMask.FULL, t, c);
      }
    }
    return result;
  }

  /** Whether the sets have a common object. Only chunks that exist in both can contain one. */
  boolean intersects(ObjectSet other) {
    for (int c = Math.min(chunks.length, other.chunks.length) - 1; c >= 0; c--) {
      long[] s = chunks[c];
      long[] t = other.chunks[c];
      if (s != null && t != null) {
        for (int w = 0; w < WORDS; w++) {
          if ((s[w] & t[w]) != 0) {
            return true;
          }
        }
      }
    }
    return false;
  }

  /**
   * A copy that shares all chunks with this set until one of them changes. Neither set owns any
   * chunk afterwards, so whichever changes one first copies it.
   */
  ObjectSet copy() {
    ObjectSet copy = new ObjectSet();
    copy.chunks = chunks.clone();
    copy.owned = new long[owned.length];
    Arrays.fill(owned, 0);
    return copy;
  }

  /**
   * Shares the chunks of this set with the other sets for which this was called with the table.
   * Each chunk is replaced by its representative in the table, which can be that of another set.
   * Afterwards, this set owns no chunk. This is also necessary for a chunk that represents itself,
   * since other sets can share it from now on.
   */
  void shareEqualChunks(ChunkTable table) {
    for (int c = 0; c < chunks.length; c++) {
      if (chunks[c] != null) {
        chunks[c] = table.representative(chunks[c]);
      }
    }
    Arrays.fill(owned, 0);
  }

  /**
   * Lets this set share the chunk of {@code source}, which must have all objects of the own one.
   * Neither set owns the chunk afterwards. Both must have space for it, see {@link #ensureChunks}.
   */
  private void share(ObjectSet source, int c) {
    chunks[c] = source.chunks[c];
    owned[c >>> 6] &= ~(1L << c);
    source.owned[c >>> 6] &= ~(1L << c);
  }

  /**
   * The chunk, in a form that may be changed: it is created if this set has no objects in it, and
   * copied if other sets may share it. This set owns it afterwards.
   */
  private long[] writable(int c) {
    if (chunks[c] == null) {
      chunks[c] = new long[WORDS];
      setOwned(c);
    } else if (!isOwned(c)) {
      chunks[c] = chunks[c].clone();
      setOwned(c);
    }
    return chunks[c];
  }

  /**
   * Whether this set is the only one that uses the chunk, so that it may be changed. If this is
   * false, the chunk may be shared. It is not known whether other sets still use it, so it is
   * copied in any case.
   */
  private boolean isOwned(int c) {
    return (owned[c >>> 6] & (1L << c)) != 0;
  }

  /** Marks the chunk as one that only this set uses. */
  private void setOwned(int c) {
    owned[c >>> 6] |= 1L << c;
  }

  /**
   * Enlarges the arrays so that they have space for {@code count} chunks. New chunks have no
   * objects, hence they are null.
   */
  private void ensureChunks(int count) {
    if (count > chunks.length) {
      chunks = Arrays.copyOf(chunks, count);
      int words = (count + 63) >>> 6;
      if (words > owned.length) {
        owned = Arrays.copyOf(owned, words);
      }
    }
  }
}
