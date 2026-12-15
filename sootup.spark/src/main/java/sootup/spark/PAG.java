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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.graph4j.Digraph;
import org.graph4j.GraphBuilder;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import sootup.spark.PAGEdge.EdgeType;
import sootup.spark.node.AllocationNode;
import sootup.spark.node.InstanceFieldRefNode;
import sootup.spark.node.Node;
import sootup.spark.node.StaticFieldRefNode;
import sootup.spark.node.VariableNode;

/**
 * The pointer assignment graph. It numbers the nodes and stores the edges compactly; {@link
 * #getDelegate()} gives them as a graph for inspection.
 */
@Slf4j
public class PAG {

  private final SparkOptions options;

  private final Map<Node, Integer> nodeNumbers = new HashMap<>();
  private final List<Node> nodes = new ArrayList<>();

  /** (source, target) of each edge, to the ordinal of its type */
  private final LongIntMap edgeTypes = new LongIntMap();

  /** The edges in the order in which they were added: source, target */
  private final IntList edges = new IntList();

  /** Created when it is asked for, and then extended by the edges that are new */
  private @Nullable Digraph<Node, PAGEdge> delegate;

  private int edgesInDelegate = 0;

  public PAG(@NonNull SparkOptions options) {
    this.options = options;
  }

  public SparkOptions getOptions() {
    return options;
  }

  /** Receives the edges of the graph with the numbers of their nodes, see {@link #forEachEdge}. */
  @FunctionalInterface
  interface EdgeConsumer {
    void accept(int source, int target, EdgeType type);
  }

  /** Gives all edges in the order in which they were added. */
  void forEachEdge(@NonNull EdgeConsumer consumer) {
    for (int i = 0; i < edges.size(); i += 2) {
      int source = edges.get(i);
      int target = edges.get(i + 1);
      consumer.accept(
          source, target, EdgeType.values()[edgeTypes.get(LongIntMap.pair(source, target))]);
    }
  }

  /**
   * The nodes that have edges, and the edges, as a graph. Changing the graph does not change the
   * PAG.
   */
  @NonNull
  public Digraph<Node, PAGEdge> getDelegate() {
    if (delegate == null) {
      delegate = GraphBuilder.empty().buildDigraph();
    }
    for (; edgesInDelegate < edges.size(); edgesInDelegate += 2) {
      int source = edges.get(edgesInDelegate);
      int target = edges.get(edgesInDelegate + 1);
      EdgeType type = EdgeType.values()[edgeTypes.get(LongIntMap.pair(source, target))];
      delegate.addLabeledEdge(vertex(source), vertex(target), PAGEdge.of(type));
    }
    return delegate;
  }

  private int vertex(int number) {
    Node node = nodes.get(number);
    int vertex = delegate.findVertex(node);
    return vertex == -1 ? delegate.addLabeledVertex(node) : vertex;
  }

  /**
   * Adds the edge from {@code source} to {@code target}, labeled by the kinds of its nodes.
   *
   * @return whether the edge is new: false if the PAG already has it, it connects a node to itself,
   *     or it connects nodes no edge can connect
   */
  public boolean addEdge(Node source, Node target) {
    EdgeType type = edgeType(source, target);
    return type != null && addEdge(numberOf(source), numberOf(target), type);
  }

  /**
   * With {@code simpleEdgesBidirectional}, the reverse edge is added along with the edge, so the
   * edge alone tells whether the pair is new.
   */
  boolean addEdge(int source, int target, @NonNull EdgeType type) {
    // a = a changes no points-to set; the digraph has no self-loops
    if (source == target
        || !edgeTypes.putIfAbsent(LongIntMap.pair(source, target), type.ordinal())) {
      return false;
    }
    edges.add(source);
    edges.add(target);
    if (options.isSimpleEdgesBidirectional()
        && edgeTypes.putIfAbsent(LongIntMap.pair(target, source), type.ordinal())) {
      edges.add(target);
      edges.add(source);
    }
    return true;
  }

  /** The type of the edge between the nodes, or null if no edge can connect them */
  static @Nullable EdgeType edgeType(@NonNull Node source, @NonNull Node target) {
    // a static field behaves like a global variable: writes and reads are assignments
    if (source instanceof StaticFieldRefNode && target instanceof VariableNode) {
      return EdgeType.ASSIGNMENT;
    } else if (source instanceof VariableNode) {
      if (target instanceof VariableNode || target instanceof StaticFieldRefNode) {
        return EdgeType.ASSIGNMENT;
      }
      return target instanceof InstanceFieldRefNode ? EdgeType.STORE : null;
    } else if (source instanceof InstanceFieldRefNode) {
      return EdgeType.LOAD;
    } else if (source instanceof AllocationNode) {
      // x.f = "constant" writes to the heap, like a store from a variable
      return target instanceof InstanceFieldRefNode ? EdgeType.STORE : EdgeType.ALLOCATION;
    }
    log.error("Invalid edge type for source: {} -> target: {}", source, target);
    return null;
  }

  /** The number of the node, which is assigned when it is first asked for */
  int numberOf(@NonNull Node node) {
    Integer number = nodeNumbers.putIfAbsent(node, nodes.size());
    if (number != null) {
      return number;
    }
    nodes.add(node);
    return nodes.size() - 1;
  }

  /** The number of the node, or -1 if it has none */
  int numberIfPresent(@NonNull Node node) {
    return nodeNumbers.getOrDefault(node, -1);
  }

  /** The node with the number */
  @NonNull Node node(int number) {
    return nodes.get(number);
  }

  int nodeCount() {
    return nodes.size();
  }
}
