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
 * A growable list of ints. Unlike a {@code List<Integer>}, it needs no object per element: the
 * solver stores millions of edges in such lists.
 *
 * <p>The elements are in the first {@code size} places of an array, which is replaced by a larger
 * one when it is full. For speed, indices are not checked against the size.
 */
final class IntList {

  /** The elements, followed by unused places */
  private int[] elements;

  /** How many places are in use */
  private int size;

  /** Creates an empty list with space for a few elements. */
  IntList() {
    this(4);
  }

  /**
   * Creates an empty list.
   *
   * @param capacity for how many elements there is space before the array must grow
   */
  IntList(int capacity) {
    this.elements = new int[capacity];
  }

  /** The number of elements */
  int size() {
    return size;
  }

  /** The element at the index, which must be smaller than the size */
  int get(int index) {
    return elements[index];
  }

  /** Replaces the element at the index, which must be smaller than the size. */
  void set(int index, int value) {
    elements[index] = value;
  }

  /**
   * Appends an element. A full array is replaced by one of twice the length, so that on average,
   * adding takes constant time.
   */
  void add(int value) {
    if (size == elements.length) {
      elements = Arrays.copyOf(elements, Math.max(4, size * 2));
    }
    elements[size++] = value;
  }

  /**
   * Appends all elements of the other list, in their order. If the space does not suffice, the new
   * array has space for exactly that many, or for twice the current number if that is more.
   */
  void addAll(IntList other) {
    if (size + other.size > elements.length) {
      elements = Arrays.copyOf(elements, Math.max(size + other.size, size * 2));
    }
    System.arraycopy(other.elements, 0, elements, size, other.size);
    size += other.size;
  }

  /**
   * Keeps the first {@code newSize} elements. The array keeps its length. Users compact a list in
   * place with it: they move the elements to keep to the front, and then cut off the rest.
   */
  void truncate(int newSize) {
    size = newSize;
  }
}
