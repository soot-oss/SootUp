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
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import sootup.core.types.ArrayType;
import sootup.core.types.Type;

/**
 * Solves the subset constraints of a points-to analysis incrementally. Nodes, objects and fields
 * are numbered. There are three kinds of constraints: copies {@code x = y}, loads {@code x = b.f}
 * and stores {@code b.f = y}. The field of an object is a node as well, a <i>heap cell</i>: once
 * {@code b} points to the object {@code o}, the load becomes a copy from, and the store a copy to,
 * the cell {@code o.f}.
 *
 * <p>Four techniques keep this fast:
 *
 * <ul>
 *   <li>Difference propagation: a node passes on each object once, along each of its edges, not its
 *       whole points-to set whenever that grows.
 *   <li>Cycle elimination: the nodes of a cycle of copies have equal points-to sets. They are
 *       merged into one node, their representative. New cycles appear while solving, so this is
 *       repeated.
 *   <li>Topological order: nodes are processed before the nodes they are copied to, so that objects
 *       that arrive on several ways are passed on together.
 *   <li>Type masks: the objects that a node can hold, judging by its declared type, are a set, too,
 *       so that the sets are filtered by intersecting them.
 * </ul>
 *
 * <p>These techniques partly make up for each other, so do not judge one by switching off only that
 * one. Difference propagation, for example, has no measurable effect on its own, but without it and
 * the type masks, the analysis of DaCapo programs with library code took three to five times as
 * long.
 */
final class ConstraintSolver implements TypeMask.Objects {

  /** Processes the objects that newly arrived at the receiver of call sites. */
  @FunctionalInterface
  interface ReceiverHandler {
    /**
     * Processes new objects of one receiver.
     *
     * @param sites the numbers of all call sites on the receiver, see {@link #addCallSite}
     * @param objects the new objects; may contain some that were reported before
     */
    void newObjects(@NonNull IntList sites, @NonNull ObjectSet objects);
  }

  private static final int NO_MASK = -1;

  /** Merging cycles and ordering the nodes takes time linear in the graph: not for less work */
  private static final int MIN_WORK_BETWEEN_MERGES = 50_000;

  /** Looking for equal chunks takes time linear in all points-to sets */
  private static final int MERGES_BETWEEN_SHARING = 4;

  private final TypeFilter typeFilter;

  // the nodes; the data of a merged node is at its representative
  private int nodeCount;
  private int[] representative = new int[1024];
  private ObjectSet[] pointsTo = new ObjectSet[1024];

  /** The objects that the node has not passed on yet, or null */
  private ObjectSet[] delta = new ObjectSet[1024];

  /** The number of the type mask of the node, or {@link #NO_MASK} */
  private int[] mask = new int[1024];

  /** The nodes that the node is copied to */
  private IntList[] copies = new IntList[1024];

  /** For x = b.f at b: the pairs f, x */
  private IntList[] loads = new IntList[1024];

  /** For b.f = y at b: the pairs f, y */
  private IntList[] stores = new IntList[1024];

  /** The call sites whose receiver is the node */
  private IntList[] sites = new IntList[1024];

  /** The objects that have not been reported to the call sites yet, or null */
  private ObjectSet[] unreported = new ObjectSet[1024];

  private final IntList nodesWithUnreported = new IntList();

  /** The place of the node in the order in which nodes are processed */
  private int[] position = new int[1024];

  private int[] nodeAtPosition = new int[1024];

  /** The positions of the nodes with a delta */
  private final BitSet pending = new BitSet();

  /** Along how many copies a delta was passed since cycles were last merged */
  private long work;

  private int mergesSinceSharing = 0;

  /** The number of copies, including duplicates that were not removed yet */
  private long copyCount;

  // the objects
  private final List<Type> objectTypes = new ArrayList<>();
  private final Map<Type, Integer> objectTypeNumbers = new HashMap<>();
  private int[] typeOfObject = new int[1024];

  /** The number of objects in each chunk of {@link ObjectSet} */
  private final IntList chunkSizes = new IntList();

  /** The next object numbers: strings are kept apart, as they are many and often occur together */
  private int nextObject = 0;

  private int nextString = 0;

  /** (object, field) to the node of the heap cell */
  private final LongIntMap cells = new LongIntMap();

  private final BitSet arrayElementFields = new BitSet();

  // the type masks
  private final List<TypeMask> masks = new ArrayList<>();
  private final Map<Type, Integer> maskNumbers = new HashMap<>();

  /** An empty set, kept for the next attempt to add objects, see {@link #addAccepted} */
  private ObjectSet scratch = new ObjectSet();

  /**
   * Creates a solver without nodes, objects and constraints.
   *
   * @param typeFilter decides which objects a node of a declared type can hold
   */
  ConstraintSolver(@NonNull TypeFilter typeFilter) {
    this.typeFilter = typeFilter;
  }

  /**
   * Creates a node that holds objects of the given declared type.
   *
   * @param declared the type by which the objects that arrive at the node are filtered; all nodes
   *     of one type share a type mask
   * @return the number of the node; it stays valid when the node is merged, see {@link #find}
   */
  int newNode(@NonNull Type declared) {
    return newNodeWithMask(maskNumber(declared));
  }

  /**
   * Creates a node with the given type mask. It represents itself, and gets the last position in
   * the order of processing. As node numbers and positions have no gaps, that position is its
   * number. A sweep of {@link #propagate} thus also reaches the nodes that are created during the
   * sweep.
   *
   * @param maskNumber the index in {@link #masks}, or {@link #NO_MASK} if the node can hold all
   *     objects
   */
  private int newNodeWithMask(int maskNumber) {
    int node = nodeCount++;
    if (node == representative.length) {
      growNodes(node * 2);
    }
    representative[node] = node;
    mask[node] = maskNumber;
    position[node] = node;
    nodeAtPosition[node] = node;
    return node;
  }

  /**
   * Enlarges all arrays that are indexed by node, or by position, to the given length. The sets and
   * lists of the new elements stay null until they are needed, as many nodes never have any.
   */
  private void growNodes(int capacity) {
    representative = Arrays.copyOf(representative, capacity);
    pointsTo = Arrays.copyOf(pointsTo, capacity);
    delta = Arrays.copyOf(delta, capacity);
    mask = Arrays.copyOf(mask, capacity);
    copies = Arrays.copyOf(copies, capacity);
    loads = Arrays.copyOf(loads, capacity);
    stores = Arrays.copyOf(stores, capacity);
    sites = Arrays.copyOf(sites, capacity);
    unreported = Arrays.copyOf(unreported, capacity);
    position = Arrays.copyOf(position, capacity);
    nodeAtPosition = Arrays.copyOf(nodeAtPosition, capacity);
  }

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
   * <p>The type is stored as a number, so that type masks and the dispatch of calls can use arrays
   * and integer keys instead of comparing types.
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
        objectTypeNumbers.computeIfAbsent(
            type,
            t -> {
              objectTypes.add(t);
              return objectTypes.size() - 1;
            });
    int chunk = next >>> ObjectSet.CHUNK_SHIFT;
    chunkSizes.set(chunk, chunkSizes.get(chunk) + 1);
    return next;
  }

  /** The number of the type of the object; equal types have equal numbers */
  @Override
  public int typeNumberOf(int object) {
    return typeOfObject[object];
  }

  /**
   * The number of objects that were created in the chunk so far. A type mask compares it with the
   * number of objects it has looked at, to find out whether it must be completed.
   */
  @Override
  public int countInChunk(int chunk) {
    return chunkSizes.get(chunk);
  }

  /** The type with the given number, see {@link #typeNumberOf} */
  @Override
  public @NonNull Type type(int number) {
    return objectTypes.get(number);
  }

  /**
   * Declares that the field stands for the elements of arrays. The cells of this field are filtered
   * by the element type of their array, see {@link #cell}.
   */
  void setArrayElementField(int field) {
    arrayElementFields.set(field);
  }

  /**
   * The points-to set of the node, i.e. that of its representative. It is the set that the solver
   * works on, not a copy, so it must not be changed. It is complete once {@link #propagate} has
   * returned.
   */
  @NonNull ObjectSet pointsTo(int node) {
    ObjectSet set = pointsTo[find(node)];
    return set == null ? new ObjectSet() : set;
  }

  /**
   * The node that stands for the given node and all others that are known to be equal to it.
   *
   * <p>Merged nodes form trees, in which {@link #representative} leads to the parent and the root
   * represents itself. This follows the path to the root. On the way, it lets each visited node
   * point to its grandparent (path halving), so that later searches are shorter.
   */
  int find(int node) {
    while (representative[node] != node) {
      representative[node] = representative[representative[node]];
      node = representative[node];
    }
    return node;
  }

  /**
   * The node of the field of the object, or -1 if it has not been accessed. Other than {@link
   * #cell}, it creates no node, so that queries do not change the solver.
   */
  int cellIfPresent(int object, int field) {
    return cells.get(LongIntMap.pair(object, field));
  }

  /**
   * Calls the consumer with the pair of object and field, and the node, of each heap cell. The pair
   * is encoded by {@link LongIntMap#pair}. The node may have been merged, see {@link #find}.
   */
  void forEachCell(LongIntMap.@NonNull EntryConsumer consumer) {
    cells.forEach(consumer);
  }

  /**
   * The node of the field of the object. It is created at the first access, because most objects
   * have many fields that are never accessed through the analyzed code.
   *
   * <p>Arrays are covariant: a local typed Object[] may point to a String[], and storing an Integer
   * through it compiles. Only at runtime does the JVM reject the store, with an
   * ArrayStoreException. Without a filter, the Integer would be added to the String[]. So the cell
   * of array elements gets the type mask of the element type of the array.
   *
   * <p>Stores into fields are not filtered, as in Soot: Java only allows storing a value whose
   * static type is a subtype of the field's, and the local it comes from already holds only such
   * objects.
   */
  private int cell(int object, int field) {
    long key = LongIntMap.pair(object, field);
    int cell = cells.get(key);
    if (cell == LongIntMap.ABSENT) {
      Type objectType = objectTypes.get(typeOfObject[object]);
      cell =
          newNodeWithMask(
              arrayElementFields.get(field) && objectType instanceof ArrayType arrayType
                  ? maskNumber(arrayType.getElementType())
                  : NO_MASK);
      cells.putIfAbsent(key, cell);
    }
    return cell;
  }

  // ---- constraints ----

  /**
   * Adds the constraint that the node points to the object, if the type of the node allows it. The
   * object is passed on by the next {@link #propagate}.
   */
  void addObject(int node, int object) {
    int n = find(node);
    if (mask[n] == NO_MASK || masks.get(mask[n]).accepts(object)) {
      ObjectSet single = new ObjectSet();
      single.add(object);
      addAccepted(n, single, null);
    }
  }

  /**
   * Adds the objects to the points-to set of the node, as far as its type allows it.
   *
   * @param objects is not changed; the node may share chunks with it afterwards
   */
  void addObjects(int node, @NonNull ObjectSet objects) {
    int n = find(node);
    addAccepted(n, objects, mask[n] == NO_MASK ? null : masks.get(mask[n]));
  }

  /**
   * Adds objects to a node and remembers those that are new there.
   *
   * <p>{@link ObjectSet#addAll(ObjectSet, TypeMask, ObjectSet)} does both in one pass: it enlarges
   * the points-to set and puts the new objects into a second set. If the node already has a delta,
   * i.e. other objects that it has not passed on yet, then that is the second set. Otherwise it is
   * {@link #scratch}, an empty set. Only if something is new does this set become the delta of the
   * node, with a new scratch set to replace it, and the node is marked as pending. Most attempts to
   * add objects find nothing new, and this way they create no set.
   *
   * @param n a representative
   * @param objects the objects to add
   * @param typeMask the objects that the node can hold, or null if the given ones need no filter
   */
  private void addAccepted(int n, ObjectSet objects, @Nullable TypeMask typeMask) {
    if (pointsTo[n] == null) {
      pointsTo[n] = new ObjectSet();
    }
    ObjectSet added = delta[n] == null ? scratch : delta[n];
    if (pointsTo[n].addAll(objects, typeMask, added)) {
      if (added == scratch) {
        delta[n] = scratch;
        scratch = new ObjectSet();
        pending.set(position[n]);
      }
    }
  }

  /**
   * Adds the constraint target = source: all objects of the source flow to the target.
   *
   * <p>The edge is stored at the source, so that {@link #process} passes on the objects that arrive
   * there later. The objects that are already there are added to the target at once, because the
   * delta of the source does not contain those that it has passed on along its other edges.
   *
   * <p>A copy between nodes that were merged is dropped. An edge that exists already is added
   * again, since searching for it would take longer; {@link #removeDuplicateCopies} cleans up
   * later.
   */
  void addCopy(int source, int target) {
    int s = find(source);
    int t = find(target);
    if (s == t) {
      return;
    }
    if (copies[s] == null) {
      copies[s] = new IntList();
    }
    copies[s].add(t);
    copyCount++;
    if (pointsTo[s] != null) {
      addObjects(t, pointsTo[s]);
    }
  }

  /**
   * Adds the constraint target = base.field.
   *
   * <p>For each object {@code o} of the base, it means a copy from the cell {@code o.field} to the
   * target. The load is stored at the base, so that {@link #process} adds these copies for the
   * objects that arrive there later. For those that are already there, they are added at once.
   */
  void addLoad(int base, int field, int target) {
    int b = find(base);
    if (loads[b] == null) {
      loads[b] = new IntList();
    }
    loads[b].add(field);
    loads[b].add(target);
    if (pointsTo[b] != null) {
      // a copy: the new edges can change the points-to set of the base, e.g. for x = x.f
      applyLoad(pointsTo[b].copy(), field, target);
    }
  }

  /**
   * Adds the constraint base.field = source.
   *
   * <p>It is the counterpart of {@link #addLoad}: for each object {@code o} of the base, now and
   * later, it means a copy from the source to the cell {@code o.field}.
   */
  void addStore(int base, int field, int source) {
    int b = find(base);
    if (stores[b] == null) {
      stores[b] = new IntList();
    }
    stores[b].add(field);
    stores[b].add(source);
    if (pointsTo[b] != null) {
      applyStore(pointsTo[b].copy(), field, source);
    }
  }

  /**
   * Adds a copy from the cell of the field to the target, for each of the objects.
   *
   * @param objects must not be the points-to set of a node, but a copy or a delta that was taken
   *     from its node: the new copies can enlarge the points-to set of any node during the
   *     iteration
   */
  private void applyLoad(ObjectSet objects, int field, int target) {
    for (int o = objects.next(0); o >= 0; o = objects.next(o + 1)) {
      addCopy(cell(o, field), target);
    }
  }

  /**
   * Adds a copy from the source to the cell of the field, for each of the objects.
   *
   * @param objects see {@link #applyLoad}
   */
  private void applyStore(ObjectSet objects, int field, int source) {
    for (int o = objects.next(0); o >= 0; o = objects.next(o + 1)) {
      addCopy(source, cell(o, field));
    }
  }

  /**
   * Registers a call site, whose targets depend on the objects of the receiver. The site is stored
   * at the receiver, so that {@link #process} reports the objects that arrive there later. The
   * objects that are already there are reported, too.
   *
   * <p>Objects are collected per receiver, not per site. Hence the other sites of the receiver get
   * these objects again. This changes nothing, as the {@link ReceiverHandler} has handled them.
   *
   * @param site a number that the {@link ReceiverHandler} understands
   */
  void addCallSite(int receiver, int site) {
    int r = find(receiver);
    if (sites[r] == null) {
      sites[r] = new IntList(2);
    }
    sites[r].add(site);
    if (pointsTo[r] != null) {
      // the other sites of the receiver get these objects again, which changes nothing
      report(r, pointsTo[r]);
    }
  }

  /**
   * Remembers the objects for the next {@link #reportReceivers}. A receiver enters the list of
   * nodes with unreported objects together with the first of them, hence only once.
   */
  private void report(int receiver, ObjectSet objects) {
    if (unreported[receiver] == null) {
      unreported[receiver] = new ObjectSet();
      nodesWithUnreported.add(receiver);
    }
    unreported[receiver].addAll(objects);
  }

  /**
   * Calls the handler for each receiver that points to new objects since the last time.
   *
   * <p>The handler may add nodes, constraints and call sites, and thereby report further objects.
   * So this works in two steps: it first takes all unreported objects and a copy of the sites out
   * of the solver, and only then calls the handler. What the handler causes to be reported waits
   * for the next call of this method.
   *
   * <p>A node in the list can have been merged since. Then it has no unreported objects anymore, as
   * its representative took them over and is in the list itself.
   */
  void reportReceivers(@NonNull ReceiverHandler handler) {
    int count = nodesWithUnreported.size();
    IntList[] reportedSites = new IntList[count];
    ObjectSet[] reportedObjects = new ObjectSet[count];
    for (int i = 0; i < count; i++) {
      // a merged node passed its objects to its representative
      int node = nodesWithUnreported.get(i);
      if (unreported[node] != null) {
        reportedSites[i] = new IntList(sites[node].size());
        reportedSites[i].addAll(sites[node]);
        reportedObjects[i] = unreported[node];
        unreported[node] = null;
      }
    }
    nodesWithUnreported.truncate(0);
    for (int i = 0; i < count; i++) {
      if (reportedSites[i] != null) {
        handler.newObjects(reportedSites[i], reportedObjects[i]);
      }
    }
  }

  // ---- solving ----

  /**
   * Passes all objects on until nothing changes, i.e. until no node has a delta.
   *
   * <p>This is done in sweeps over the pending nodes, in the order of their positions. After {@link
   * #order}, a node comes before those it is copied to, unless both are in a cycle. So the objects
   * that reach a node on several ways within a sweep are all there when the node is processed, and
   * it passes them on together. What a node adds to a node at an earlier position waits for the
   * next sweep.
   *
   * <p>Processing loads and stores adds copies, which create new cycles and make the order
   * outdated. Hence cycles are merged and nodes ordered again from time to time. As this takes time
   * linear in the size of the graph, it is only done after the objects were passed along a number
   * of edges that is in proportion to that size, see {@link #work}. Equal chunks are searched for
   * even less often. Both happen between sweeps, as merging changes the positions.
   */
  void propagate() {
    while (!pending.isEmpty()) {
      if (work > Math.max(MIN_WORK_BETWEEN_MERGES, (copyCount + nodeCount) / 2)) {
        mergeCycles();
        work = 0;
        if (++mergesSinceSharing == MERGES_BETWEEN_SHARING) {
          shareEqualChunks();
        }
      }
      // one sweep in topological order; what a later node adds to an earlier one waits
      for (int p = pending.nextSetBit(0); p >= 0; p = pending.nextSetBit(p + 1)) {
        pending.clear(p);
        process(nodeAtPosition[p]);
      }
    }
  }

  /**
   * Lets points-to sets share the chunks that are equal, which are almost all in practice. It saves
   * much of the memory, and the time to compare the chunks later.
   *
   * <p>Sets share chunks anyway if one was copied from the other. But equal chunks also come about
   * independently, e.g. if two nodes get the same objects in different order. To find them, this
   * looks up each chunk of each set in a table, and replaces it by the first one with equal
   * contents. The table is only needed meanwhile.
   */
  void shareEqualChunks() {
    mergesSinceSharing = 0;
    ChunkTable table = new ChunkTable();
    for (int n = 0; n < nodeCount; n++) {
      if (pointsTo[n] != null) {
        pointsTo[n].shareEqualChunks(table);
      }
      if (delta[n] != null) {
        delta[n].shareEqualChunks(table);
      }
    }
  }

  /**
   * Passes the delta of the node on.
   *
   * <p>The delta is taken from the node first. If the objects come back to the node through a
   * cycle, or if more arrive, the node gets a new delta and is marked as pending again. Then the
   * objects are used in four ways:
   *
   * <ol>
   *   <li>They are reported to the call sites whose receiver is the node.
   *   <li>They are added to all nodes that the node is copied to. Only this counts as {@link
   *       #work}.
   *   <li>For each load from the node, the cells of the objects are copied to its target.
   *   <li>For each store to the node, its source is copied to the cells of the objects.
   * </ol>
   *
   * <p>The last two create edges, along which {@link #addCopy} passes all objects that are already
   * known.
   *
   * @param node the node at a pending position; without a delta, there is nothing to do
   */
  private void process(int node) {
    ObjectSet objects = delta[node];
    if (objects == null) {
      return;
    }
    delta[node] = null;
    if (sites[node] != null) {
      report(node, objects);
    }
    IntList targets = copies[node];
    if (targets != null) {
      work += targets.size();
      for (int i = 0; i < targets.size(); i++) {
        int target = find(targets.get(i));
        if (target != node) {
          addObjects(target, objects);
        }
      }
    }
    IntList loaded = loads[node];
    if (loaded != null) {
      for (int i = 0; i < loaded.size(); i += 2) {
        applyLoad(objects, loaded.get(i), loaded.get(i + 1));
      }
    }
    IntList stored = stores[node];
    if (stored != null) {
      for (int i = 0; i < stored.size(); i += 2) {
        applyStore(objects, stored.get(i), stored.get(i + 1));
      }
    }
  }

  /**
   * Merges the nodes of each cycle of copies, and orders the nodes topologically.
   *
   * <p>The nodes of a cycle pass all of their objects to each other, so that their points-to sets
   * get equal, provided that they filter by the same type. So cycles are only searched for among
   * copies between nodes with the same type mask. Nodes with different masks stay apart, as their
   * points-to sets differ.
   *
   * <p>It works as follows:
   *
   * <ol>
   *   <li>Find the strongly connected components of these copies.
   *   <li>Merge all nodes of a component into the one with the smallest number. {@code common}
   *       collects which objects all of them had, for {@link #finishMerge}.
   *   <li>Let the edges lead to the representatives, and drop the duplicates that this causes.
   *   <li>Order the nodes by all copies, whatever their masks.
   * </ol>
   */
  void mergeCycles() {
    int[] component = new ComponentFinder(true).components();
    int[] first = new int[nodeCount];
    Arrays.fill(first, -1);
    ObjectSet[] common = new ObjectSet[nodeCount];
    for (int n = 0; n < nodeCount; n++) {
      if (representative[n] == n) {
        int c = component[n];
        if (first[c] < 0) {
          first[c] = n;
        } else {
          merge(first[c], n, common);
        }
      }
    }
    for (int r = 0; r < nodeCount; r++) {
      if (common[r] != null) {
        finishMerge(r, common[r]);
      }
    }
    removeDuplicateCopies();
    order();
  }

  /**
   * Moves all data of the node {@code n} to the node {@code r}, which represents it from now on:
   * {@code r} gets the union of the points-to sets, deltas and unreported objects, and the edges
   * and call sites of both. {@link #finishMerge} must follow when all nodes of the cycle are
   * merged.
   *
   * @param common per representative: the objects that all nodes merged so far had, or null if this
   *     is the first merge into it. It is intersected with the points-to set of {@code n}, as
   *     {@code common \ (common \ other)}.
   */
  private void merge(int r, int n, ObjectSet[] common) {
    if (common[r] == null) {
      common[r] = pointsTo[r] == null ? new ObjectSet() : pointsTo[r].copy();
      if (pointsTo[r] == null) {
        pointsTo[r] = new ObjectSet();
      }
    }
    ObjectSet other = pointsTo[n] == null ? new ObjectSet() : pointsTo[n];
    // common = common and other
    common[r] = common[r].minus(common[r].minus(other));
    pointsTo[r].addAll(other);
    if (delta[n] != null) {
      if (delta[r] == null) {
        delta[r] = delta[n];
      } else {
        delta[r].addAll(delta[n]);
      }
    }
    copies[r] = concat(copies[r], copies[n]);
    loads[r] = concat(loads[r], loads[n]);
    stores[r] = concat(stores[r], stores[n]);
    sites[r] = concat(sites[r], sites[n]);
    if (unreported[n] != null) {
      report(r, unreported[n]);
    }
    representative[n] = r;
    pointsTo[n] = null;
    delta[n] = null;
    copies[n] = null;
    loads[n] = null;
    stores[n] = null;
    sites[n] = null;
    unreported[n] = null;
  }

  /**
   * Appends {@code b} to {@code a}, where null stands for an empty list. Returns one of the two
   * lists, to which the other one must not be used anymore.
   */
  private static IntList concat(IntList a, IntList b) {
    if (a == null) {
      return b;
    }
    if (b != null) {
      a.addAll(b);
    }
    return a;
  }

  /**
   * Restores, after a merge, that each edge of a node has passed on all of its objects but the
   * delta.
   *
   * <p>The representative now has the edges of all merged nodes. An object that each of them had
   * was passed along all of these edges, or is in the delta. But an object that one of them lacked
   * has not been passed along the edges of that node. So all objects that are not common are added
   * to the delta, and reported to the call sites. For some edges this is a repetition, which
   * changes nothing.
   *
   * <p>Also, the merged nodes often have the same loads and stores, of which one is kept.
   *
   * @param r the representative
   * @param common the objects that all merged nodes had
   */
  private void finishMerge(int r, ObjectSet common) {
    ObjectSet rest = pointsTo[r].minus(common);
    if (!rest.isEmpty()) {
      if (delta[r] == null) {
        delta[r] = rest;
      } else {
        delta[r].addAll(rest);
      }
      if (sites[r] != null) {
        report(r, rest);
      }
    }
    loads[r] = withoutDuplicatePairs(loads[r]);
    stores[r] = withoutDuplicatePairs(stores[r]);
  }

  /**
   * The loads or stores without duplicates.
   *
   * @param pairs the list of field, node, field, node, and so on, or null
   * @return a new list, in which the nodes are representatives: two loads of the same field are
   *     also duplicates if their targets were merged
   */
  private IntList withoutDuplicatePairs(IntList pairs) {
    if (pairs == null) {
      return null;
    }
    LongIntMap seen = new LongIntMap();
    IntList result = new IntList();
    for (int i = 0; i < pairs.size(); i += 2) {
      int other = find(pairs.get(i + 1));
      if (seen.putIfAbsent(LongIntMap.pair(pairs.get(i), other), 0)) {
        result.add(pairs.get(i));
        result.add(other);
      }
    }
    return result;
  }

  /**
   * Lets all copies lead to representatives, and removes those that lead to the node itself or to
   * the same target as another copy of the node. Afterwards {@link #copyCount} is exact.
   *
   * <p>To find duplicates without a set per node, {@code seenFrom} stores for each target the last
   * node that had a copy to it. If that is the current node, the copy is a duplicate. The copies
   * that are kept move to the front of the list, which is then truncated.
   */
  private void removeDuplicateCopies() {
    int[] seenFrom = new int[nodeCount];
    Arrays.fill(seenFrom, -1);
    copyCount = 0;
    for (int n = 0; n < nodeCount; n++) {
      IntList targets = copies[n];
      if (targets != null) {
        int kept = 0;
        for (int i = 0; i < targets.size(); i++) {
          int target = find(targets.get(i));
          if (target != n && seenFrom[target] != n) {
            seenFrom[target] = n;
            targets.set(kept++, target);
          }
        }
        targets.truncate(kept);
        copyCount += kept;
      }
    }
  }

  /**
   * Assigns the positions, such that a node comes before the nodes it is copied to. This is not
   * possible for nodes in a cycle, i.e. one that {@link #mergeCycles} left because of different
   * type masks. Such a cycle is put as a whole before the nodes it leads to.
   *
   * <p>Tarjan's algorithm finishes a component only after all components that can be reached from
   * it. Hence the reverse order in which it finishes the nodes is the one that is needed. Merged
   * nodes keep a position, too, but have no data. As {@link #pending} contains positions, it is
   * built anew from the nodes that have a delta.
   */
  private void order() {
    ComponentFinder finder = new ComponentFinder(false);
    finder.components();
    pending.clear();
    for (int i = 0; i < nodeCount; i++) {
      int n = finder.finished[nodeCount - 1 - i];
      nodeAtPosition[i] = n;
      position[n] = i;
      if (delta[n] != null) {
        pending.set(i);
      }
    }
  }

  /**
   * Tarjan's algorithm for strongly connected components: sets of nodes that can all reach each
   * other through copies. It works without recursion, as chains of copies can be longer than the
   * stack of a thread allows.
   *
   * <p>A depth-first search numbers the nodes in the order in which it enters them. Each node also
   * has a low value: the smallest number of a node in an unfinished component that the search has
   * found to be reachable from it. If, at the end, the low value of a node is its own number, then
   * no earlier node is reachable, and the node and all that were entered after it and are still
   * open form a component.
   */
  private final class ComponentFinder {

    /** Whether to follow only copies between nodes with the same type mask */
    private final boolean sameMaskOnly;

    /** The number of the component of each node, or -1 while it is not complete */
    private final int[] component = new int[nodeCount];

    /** The nodes in the order in which their components were completed */
    private final int[] finished = new int[nodeCount];

    /** When the node was entered, or 0 if it was not visited yet */
    private final int[] index = new int[nodeCount];

    /** The low value of the node, see above */
    private final int[] low = new int[nodeCount];

    /** Which copy of the node to follow next */
    private final int[] nextCopy = new int[nodeCount];

    /** The nodes from the root of the search to the current node */
    private final int[] path = new int[nodeCount];

    /** The entered nodes whose component is not complete, in the order they were entered */
    private final int[] open = new int[nodeCount];

    private int openSize;
    private int visited;
    private int finishedCount;
    private int componentCount;

    /** Prepares a search on the current graph. An instance is used for one search only. */
    ComponentFinder(boolean sameMaskOnly) {
      this.sameMaskOnly = sameMaskOnly;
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
     *   <li>If it has another copy, follow it. A target that was not visited is appended to the
     *       path. One that is still open can reach the current node, so its number lowers the low
     *       value. One in a finished component does not matter.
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
        IntList targets = copies[n];
        if (targets != null && nextCopy[n] < targets.size()) {
          int target = find(targets.get(nextCopy[n]++));
          if (sameMaskOnly && mask[target] != mask[n]) {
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
     * consists of {@code n} and all nodes that were opened after it and are still open. They also
     * get the next places in the order in which nodes are finished, on which {@link #order} relies.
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

  // ---- type masks ----

  /**
   * The number of the type mask for the declared type, which is created if there is none yet. All
   * nodes of a type share a mask, so that each object is checked against the type only once, and so
   * that {@link #mergeCycles} can compare masks by their numbers.
   *
   * @return the index in {@link #masks}, or {@link #NO_MASK} if nodes of this type can hold all
   *     objects
   */
  private int maskNumber(Type declared) {
    if (typeFilter.holdsAll(declared)) {
      return NO_MASK;
    }
    return maskNumbers.computeIfAbsent(
        declared,
        d -> {
          masks.add(new TypeMask(d, typeFilter, this));
          return masks.size() - 1;
        });
  }
}
