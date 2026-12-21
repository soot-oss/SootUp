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

import it.unimi.dsi.fastutil.longs.Long2IntMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import java.util.ArrayList;
import java.util.Arrays;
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
 * The pointer assignment graph. It numbers the nodes and stores each edge once, with its type;
 * {@link #getDelegate()} gives them as a graph for inspection.
 */
@Slf4j
public class PAG {

  /** {@link #addEdge(int, int, EdgeType)} added the edge from the source to the target */
  static final int FORWARD = 1;

  /**
   * {@link #addEdge(int, int, EdgeType)} added the reverse of an assignment, from the target to the
   * source, which passes on objects as well
   */
  static final int BACKWARD = 2;

  private static final EdgeType[] EDGE_TYPES = EdgeType.values();

  private final SparkOptions options;

  private final Map<Node, Integer> nodeNumbers = new HashMap<>();
  private final List<Node> nodes = new ArrayList<>();

  /** (source, target) of each edge, to the ordinal of its type */
  private final Long2IntOpenHashMap edgeTypes = IntPairs.newMap();

  /**
   * Counts the changes of the edges, so that {@link #delegate} can tell whether it is up to date
   */
  private int changes = 0;

  /** The graph that {@link #getDelegate()} gave last, or null */
  private @Nullable Digraph<Node, PAGEdge> delegate;

  /** The value of {@link #changes} when {@link #delegate} was created */
  private int changesInDelegate = -1;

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

  /** Gives all edges, in no particular order. */
  void forEachEdge(@NonNull EdgeConsumer consumer) {
    for (Long2IntMap.Entry edge : edgeTypes.long2IntEntrySet()) {
      long key = edge.getLongKey();
      consumer.accept(IntPairs.first(key), IntPairs.second(key), EDGE_TYPES[edge.getIntValue()]);
    }
  }

  /**
   * The nodes that have edges, and the edges, as a graph. It is a copy, which is created again when
   * the PAG has changed since the last call: later changes of the PAG do not change it. It must not
   * be changed, as calls in between return the same graph.
   */
  @NonNull
  public Digraph<Node, PAGEdge> getDelegate() {
    if (delegate == null || changesInDelegate != changes) {
      Digraph<Node, PAGEdge> graph = GraphBuilder.empty().buildDigraph();
      int[] vertices = new int[nodes.size()];
      Arrays.fill(vertices, -1);
      forEachEdge(
          (source, target, type) ->
              graph.addLabeledEdge(
                  vertex(graph, vertices, source),
                  vertex(graph, vertices, target),
                  PAGEdge.of(type)));
      delegate = graph;
      changesInDelegate = changes;
    }
    return delegate;
  }

  private int vertex(Digraph<Node, PAGEdge> graph, int[] vertices, int number) {
    if (vertices[number] == -1) {
      vertices[number] = graph.addLabeledVertex(nodes.get(number));
    }
    return vertices[number];
  }

  /**
   * Adds the edge from {@code source} to {@code target}, labeled by the kinds of its nodes.
   *
   * @return whether the edge is new: false if the PAG already has it, it connects a node to itself,
   *     or it connects nodes no edge can connect
   */
  public boolean addEdge(Node source, Node target) {
    EdgeType type = edgeType(source, target);
    return type != null && addEdge(numberOf(source), numberOf(target), type) != 0;
  }

  /**
   * Adds the edge, unless the PAG has it already. A {@link EdgeType#RECEIVER} edge becomes an
   * {@link EdgeType#ASSIGNMENT} when the assignment is added as well. With {@code
   * simpleEdgesBidirectional}, receiver edges are assignments, as the option asks for equal
   * points-to sets on both sides, and each edge is also added in reverse. Only the reverse of an
   * assignment passes on objects; the others show the option in {@link #getDelegate()}.
   *
   * @return which of the edges are new or have become assignments: {@link #FORWARD} and {@link
   *     #BACKWARD} or-ed together, or 0 for none
   */
  int addEdge(int source, int target, @NonNull EdgeType type) {
    // a = a changes no points-to set; the digraph has no self-loops
    if (source == target) {
      return 0;
    }
    boolean bidirectional = options.isSimpleEdgesBidirectional();
    if (bidirectional && type == EdgeType.RECEIVER) {
      type = EdgeType.ASSIGNMENT;
    }
    int added = put(source, target, type) || replaceReversed(source, target, type) ? FORWARD : 0;
    if (added != 0) {
      changes++;
    }
    if (bidirectional && put(target, source, type)) {
      changes++;
      if (type == EdgeType.ASSIGNMENT) {
        added |= BACKWARD;
      }
    }
    return added;
  }

  /** Adds the edge, or turns a receiver edge into an assignment; whether either happened */
  private boolean put(int source, int target, EdgeType type) {
    long key = IntPairs.pair(source, target);
    return edgeTypes.putIfAbsent(key, type.ordinal()) == IntPairs.ABSENT
        || (type == EdgeType.ASSIGNMENT
            && edgeTypes.replace(key, EdgeType.RECEIVER.ordinal(), type.ordinal()));
  }

  /**
   * With {@code simpleEdgesBidirectional}, replaces the reverse of a load by a store, or vice
   * versa: the reverse of {@code x.f = v} lies where {@code v = x.f} goes. The real edge has to
   * win, as only it passes on objects.
   */
  private boolean replaceReversed(int source, int target, EdgeType type) {
    long key = IntPairs.pair(source, target);
    return switch (type) {
      case LOAD -> edgeTypes.replace(key, EdgeType.STORE.ordinal(), type.ordinal());
      case STORE -> edgeTypes.replace(key, EdgeType.LOAD.ordinal(), type.ordinal());
      default -> false;
    };
  }

  /** The type of the edge between the nodes with the numbers, or null if there is none */
  @Nullable EdgeType edgeType(int source, int target) {
    int type = edgeTypes.get(IntPairs.pair(source, target));
    return type == IntPairs.ABSENT ? null : EDGE_TYPES[type];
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
