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

import lombok.Builder;
import lombok.Getter;

@Getter
@Builder
public class SparkOptions {

  public static SparkOptions defaultOptions() {
    return SparkOptions.builder().build();
  }

  /**
   * Options that emulate Variable Type Analysis (Sundaresan et al., 2000), like Soot's {@code vta}
   * option: field-based ({@code ignoreBaseObjects}), one abstract object per type ({@code
   * typesForSites}), the points-to sets computed on a CHA call graph, which they then narrow (no
   * {@code onFlyCallGraph}), and cycles of assignments collapsed ({@code simplifySccs}).
   */
  public static SparkOptions vta() {
    return SparkOptions.builder()
        .ignoreBaseObjects(true)
        .typesForSites(true)
        .onFlyCallGraph(false)
        .simplifySccs(true)
        .build();
  }

  @Builder.Default boolean ignoreBaseObjects = false; // Field-based vs. field-sensitive
  @Builder.Default boolean parmsAsFields = false; // Represent params as field ref nodes
  @Builder.Default boolean returnsAsFields = false; // Represent returns as field ref nodes

  @Builder.Default boolean typesForSites = false; // Group allocations by run-time type
  @Builder.Default boolean mergeStringBuffer = true; // Group StringBuffer allocations

  /**
   * Models the flow of objects through JDK methods without a body to analyze, like Soot's {@code
   * simulate-natives}: accesses of fields and arrays through {@code Unsafe}, {@code VarHandle} and
   * {@code AtomicReferenceFieldUpdater}, {@code System.arraycopy}, {@code Object.clone} and {@code
   * Thread.currentThread}. Without it, e.g. the values of a {@code ConcurrentHashMap} are missing.
   */
  @Builder.Default boolean simulateNatives = true;

  @Builder.Default boolean simpleEdgesBidirectional = false; // For unification-based analysis
  @Builder.Default boolean onFlyCallGraph = false; // Build interprocedural edges dynamically

  /**
   * Propagates the points-to set of each cycle of assignments once, for all its variables, like
   * Soot's {@code simplify-sccs}. The results stay the same. As in Soot, only without {@code
   * onFlyCallGraph}.
   */
  @Builder.Default boolean simplifySccs = false;

  /**
   * In on-the-fly mode: resolve reflective calls with the objects that reach them, like Soot's
   * {@code types-for-invoke}. {@code Method.invoke} calls the public instance methods of the
   * receiver objects' types whose parameters fit the argument array, {@code Class.newInstance}
   * instantiates the classes whose {@code Class} objects reach it, and the {@code Class} objects of
   * class constants, {@code Class.forName} with a constant name and {@code Object.getClass} are
   * tracked. Without {@code onFlyCallGraph}, the call graph is complete before the points-to
   * analysis runs, so this option has no effect.
   */
  @Builder.Default boolean typesForInvoke = false;

  /**
   * Keeps all objects in the points-to sets instead of only those that a local, cast or static
   * field of its declared type can hold, or an element of an array of that element type, like
   * Soot's {@code ignore-types}. Filtering by type, the default, gives smaller and more precise
   * sets; ignoring types keeps e.g. the objects that a cast rejects.
   */
  @Builder.Default boolean ignoreTypes = false;
}
