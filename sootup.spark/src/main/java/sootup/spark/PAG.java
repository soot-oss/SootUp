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

import lombok.AccessLevel;
import lombok.Getter;
import lombok.NonNull;
import lombok.experimental.FieldDefaults;
import lombok.extern.slf4j.Slf4j;
import org.graph4j.Digraph;
import org.graph4j.GraphBuilder;
import sootup.spark.node.AllocationNode;
import sootup.spark.node.InstanceFieldRefNode;
import sootup.spark.node.Node;
import sootup.spark.node.StaticFieldRefNode;
import sootup.spark.node.VariableNode;

/** Pointer assigment graph */
@Slf4j
@Getter
@FieldDefaults(makeFinal = true, level = AccessLevel.PRIVATE)
public class PAG {

  SparkOptions options;
  @NonNull Digraph<Node, PAGEdge> delegate = GraphBuilder.empty().buildDigraph();

  public PAG(@NonNull SparkOptions options) {
    this.options = options;
  }

  /**
   * Adds the edge from {@code source} to {@code target}, labeled by the kinds of its nodes.
   *
   * @return whether the edge is new: false if the PAG already has it, it connects a node to itself,
   *     or it connects nodes no edge can connect
   */
  public boolean addEdge(Node source, Node target) {
    // a static field behaves like a global variable: writes and reads are assignments
    if (source instanceof StaticFieldRefNode && target instanceof VariableNode) {
      return addEdge(source, target, PAGEdge.assignment());
    } else if (source instanceof VariableNode && target instanceof StaticFieldRefNode) {
      return addEdge(source, target, PAGEdge.assignment());
    } else if (source instanceof VariableNode) {
      if (target instanceof VariableNode) {
        return addEdge(source, target, PAGEdge.assignment());
      } else if (target instanceof InstanceFieldRefNode) {
        return addEdge(source, target, PAGEdge.store());
      }
      return false;
    } else if (source instanceof InstanceFieldRefNode) {
      return addEdge(source, target, PAGEdge.load());
    } else if (source instanceof AllocationNode) {
      // x.f = "constant" writes to the heap, like a store from a variable
      return addEdge(
          source,
          target,
          target instanceof InstanceFieldRefNode ? PAGEdge.store() : PAGEdge.allocation());
    } else {
      log.error("Invalid edge type for source: {} -> target: {}", source, target);
      return false;
    }
  }

  /**
   * With {@code simpleEdgesBidirectional}, the reverse edge is added along with the edge, so the
   * edge alone tells whether the pair is new.
   */
  private boolean addEdge(Node source, Node target, PAGEdge edge) {
    if (source.equals(target)) {
      // e.g. a = a, which changes no points-to set; the digraph has no self-loops
      return false;
    }
    int sIdx = delegate.findVertex(source);
    if (sIdx == -1) sIdx = delegate.addLabeledVertex(source);
    int tIdx = delegate.findVertex(target);
    if (tIdx == -1) tIdx = delegate.addLabeledVertex(target);
    if (delegate.containsEdge(sIdx, tIdx)) {
      return false;
    }
    delegate.addLabeledEdge(sIdx, tIdx, edge);
    if (options.isSimpleEdgesBidirectional() && !delegate.containsEdge(tIdx, sIdx)) {
      delegate.addLabeledEdge(tIdx, sIdx, edge);
    }
    return true;
  }
}
