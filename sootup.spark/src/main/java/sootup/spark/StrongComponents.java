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
import java.util.Arrays;
import java.util.function.IntUnaryOperator;

/**
 * Tarjan's algorithm for strongly connected components: sets of nodes that can all reach each other
 * through copies. It works without recursion, as chains of copies can be longer than the stack of a
 * thread allows.
 *
 * <p>A depth-first search numbers the nodes in the order in which it enters them. Each node also
 * has a low value: the smallest number of a node in an unfinished component that the search has
 * found to be reachable from it. If, at the end, the low value of a node is its own number, then no
 * earlier node is reachable, and the node and all that were entered after it and are still open
 * form a component.
 */
final class StrongComponents {

  /** Decides which copies the search follows */
  @FunctionalInterface
  interface CopyFilter {
    /** Whether to follow the copy between the representatives */
    boolean follows(int source, int target);
  }

  private final int nodeCount;

  /** The copies of each representative, to nodes that may have been merged since */
  private final IntArrayList[] copies;

  /** The representative of a node */
  private final IntUnaryOperator find;

  private final CopyFilter filter;

  /** The number of the component of each node, or -1 while it is not complete */
  private final int[] component;

  /** The nodes in the order in which their components were completed */
  private final int[] finished;

  /** When the node was entered, or 0 if it was not visited yet */
  private final int[] index;

  /** The low value of the node, see above */
  private final int[] low;

  /** Which copy of the node to follow next */
  private final int[] nextCopy;

  /** The nodes from the root of the search to the current node */
  private final int[] path;

  /** The entered nodes whose component is not complete, in the order they were entered */
  private final int[] open;

  private int openSize;
  private int visited;
  private int finishedCount;
  private int componentCount;

  /**
   * Prepares a search on the current graph. An instance is used for one search only.
   *
   * @param nodeCount the number of nodes, merged ones included
   * @param copies the copies of each representative
   * @param find the representative of a node
   * @param filter which copies to follow
   */
  StrongComponents(int nodeCount, IntArrayList[] copies, IntUnaryOperator find, CopyFilter filter) {
    this.nodeCount = nodeCount;
    this.copies = copies;
    this.find = find;
    this.filter = filter;
    component = new int[nodeCount];
    finished = new int[nodeCount];
    index = new int[nodeCount];
    low = new int[nodeCount];
    nextCopy = new int[nodeCount];
    path = new int[nodeCount];
    open = new int[nodeCount];
  }

  /** The nodes in the order in which their components were completed */
  int[] finished() {
    return finished;
  }

  /**
   * Runs the search from each node that no earlier search has visited.
   *
   * @return per node, the number of its component. Merged nodes are components of their own.
   */
  int[] components() {
    Arrays.fill(component, -1);
    for (int n = 0; n < nodeCount; n++) {
      if (index[n] == 0) {
        visitFrom(n);
      }
    }
    return component;
  }

  /**
   * Visits all nodes that can be reached from the root and were not visited yet.
   *
   * <p>{@code path} replaces the stack of a recursive search: it holds the nodes from the root to
   * the current one, and {@code nextCopy} stores where to continue in the copies of each. A round
   * of the loop does one of these steps for the last node of the path:
   *
   * <ul>
   *   <li>If it has another copy, follow it. A target that was not visited is appended to the path.
   *       One that is still open can reach the current node, so its number lowers the low value.
   *       One in a finished component does not matter.
   *   <li>Otherwise the node is finished. It leaves the path and passes its low value on to the
   *       node before it. If the low value is its own number, it completes a component.
   * </ul>
   */
  private void visitFrom(int root) {
    int depth = 0;
    path[depth++] = root;
    enter(root);
    while (depth > 0) {
      int n = path[depth - 1];
      IntArrayList targets = copies[n];
      if (targets != null && nextCopy[n] < targets.size()) {
        int target = find.applyAsInt(targets.getInt(nextCopy[n]++));
        if (!filter.follows(n, target)) {
          continue;
        }
        if (index[target] == 0) {
          path[depth++] = target;
          enter(target);
        } else if (component[target] < 0) {
          low[n] = Math.min(low[n], index[target]);
        }
        continue;
      }
      depth--;
      if (depth > 0) {
        low[path[depth - 1]] = Math.min(low[path[depth - 1]], low[n]);
      }
      if (low[n] == index[n]) {
        close(n);
      }
    }
  }

  /**
   * Numbers the node, starting with 1, as 0 stands for nodes that were not visited, and opens it:
   * it stays open until its component is complete.
   */
  private void enter(int n) {
    index[n] = low[n] = ++visited;
    open[openSize++] = n;
  }

  /**
   * Completes the component of the node {@code n}, the first of its nodes that was entered. It
   * consists of {@code n} and all nodes that were opened after it and are still open. They also get
   * the next places in the order in which nodes are finished, on which {@link ConstraintSolver}
   * relies to order the nodes.
   */
  private void close(int n) {
    int member;
    do {
      member = open[--openSize];
      component[member] = componentCount;
      finished[finishedCount++] = member;
    } while (member != n);
    componentCount++;
  }
}
