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

import java.util.Locale;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import sootup.spark.PAGEdge.EdgeType;
import sootup.spark.node.AllocationNode;
import sootup.spark.node.Node;

/**
 * One step on the way of an object from where it is created to a variable, see {@link
 * PointsToAnalysis#explain}. Each step is an edge of the {@link PAG}. The target of a step is the
 * source of the next, except between a store and the load after it: the object then passes through
 * a field of another object, which both steps give as {@code base}.
 *
 * @param source the node that the object comes from
 * @param target the node that the object gets to
 * @param type the type of the edge
 * @param base for a store, the object whose field is written, and for a load, the object whose
 *     field is read. Otherwise null.
 */
public record FlowStep(
    @NonNull Node source,
    @NonNull Node target,
    @NonNull EdgeType type,
    @Nullable AllocationNode base) {

  /** The step in readable form, e.g. {@code assignment: a in <A: void m()> -> b in <...>} */
  @Override
  public String toString() {
    String step =
        type.name().toLowerCase(Locale.ROOT)
            + ": "
            + FlowExplainer.describe(source)
            + " -> "
            + FlowExplainer.describe(target);
    return base == null ? step : step + ", a field of " + FlowExplainer.describe(base);
  }
}
