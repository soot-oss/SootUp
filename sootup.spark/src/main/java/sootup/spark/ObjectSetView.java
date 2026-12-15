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

import java.util.AbstractSet;
import java.util.Iterator;
import java.util.NoSuchElementException;
import org.jspecify.annotations.NonNull;
import sootup.spark.node.AllocationNode;

/**
 * An {@link ObjectSet} as an unmodifiable set of allocation nodes, as the public interface of the
 * analysis returns it. It stores no nodes: numbers are translated to nodes, and vice versa, when
 * they are asked for. Hence creating a view takes constant time, whatever the size of the set.
 */
final class ObjectSetView extends AbstractSet<AllocationNode> {

  private final ObjectSet objects;
  private final IncrementalPointsToAnalysis analysis;

  /** The number of objects, or -1 if they were not counted yet */
  private int size = -1;

  /**
   * Creates a view.
   *
   * @param objects must not change anymore
   * @param analysis translates between the numbers of objects and their nodes
   */
  ObjectSetView(@NonNull ObjectSet objects, @NonNull IncrementalPointsToAnalysis analysis) {
    this.objects = objects;
    this.analysis = analysis;
  }

  /**
   * The number of objects. It is counted once, at the first call, as this takes time linear in the
   * size of the bit set.
   */
  @Override
  public int size() {
    if (size < 0) {
      size = objects.size();
    }
    return size;
  }

  /** Whether there are no objects. Other than {@link #size()}, it stops at the first one. */
  @Override
  public boolean isEmpty() {
    return objects.isEmpty();
  }

  /**
   * Whether the node is in the set: the analysis looks up its number, and the bit of that number is
   * tested. A node that the analysis does not know has no number, so it is in no set.
   */
  @Override
  public boolean contains(Object o) {
    if (!(o instanceof AllocationNode node)) {
      return false;
    }
    int object = analysis.objectIfPresent(node);
    return object >= 0 && objects.contains(object);
  }

  /**
   * Iterates over the objects in the order of their numbers. The iterator stores the number of the
   * next object, or -1 at the end, and translates it to its node when that is asked for.
   */
  @Override
  public @NonNull Iterator<AllocationNode> iterator() {
    return new Iterator<>() {
      private int next = objects.next(0);

      @Override
      public boolean hasNext() {
        return next >= 0;
      }

      @Override
      public AllocationNode next() {
        if (next < 0) {
          throw new NoSuchElementException();
        }
        AllocationNode node = analysis.objectNode(next);
        next = objects.next(next + 1);
        return node;
      }
    };
  }
}
