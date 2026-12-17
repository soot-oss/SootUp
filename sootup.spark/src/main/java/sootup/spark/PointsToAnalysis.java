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

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import lombok.NonNull;
import org.graph4j.Digraph;
import sootup.core.jimple.common.Value;
import sootup.core.model.MemberResolution;
import sootup.core.model.SootField;
import sootup.core.signatures.FieldSignature;
import sootup.core.signatures.MethodSignature;
import sootup.core.types.Type;
import sootup.spark.node.AllocationNode;
import sootup.spark.node.InstanceFieldRefNode;
import sootup.spark.node.Node;

/**
 * Client-facing pointer analysis API over a SPARK {@link PAG}.
 *
 * <p>Construct via {@link #fromSolver(Solver)}. The factory triggers {@link Solver#solve()} (if the
 * PAG has not yet been built) which computes an Andersen-style fixed point over the allocation,
 * assignment, store, and load edges of the PAG. After construction the following queries are
 * supported, all keyed by Jimple {@link Value} (a local, field ref, parameter ref, {@code this},
 * etc.) plus the {@link MethodSignature} of the method that contains the value:
 *
 * <ul>
 *   <li>{@link #reachingObjects(Value, MethodSignature)} — the set of {@link AllocationNode}s the
 *       value may point to.
 *   <li>{@link #aliases(Value, MethodSignature)} — the set of PAG vertices whose points-to set
 *       intersects the query value's.
 *   <li>{@link #reachingObjects(Set, FieldSignature)} — the set of {@link AllocationNode}s that a
 *       field of given objects may point to.
 *   <li>{@link #reachingTypes(Value, MethodSignature)} — the set of run-time {@link Type}s induced
 *       by the points-to set.
 * </ul>
 *
 * <p>Values that the PAG does not model (numeric constants, arithmetic expressions, etc.) yield an
 * empty result. The raw PAG-level points-to map is also exposed via {@link #getPointsToMap()} for
 * diagnostic purposes.
 */
public class PointsToAnalysis {

  private final Solver solver;
  private final NodeFactory nodeFactory;
  private final IncrementalPointsToAnalysis solution;

  /** Created when it is asked for */
  private Map<Node, Set<AllocationNode>> pointsTo;

  /** Created when it is asked for */
  private FlowExplainer explainer;

  private PointsToAnalysis(Solver solver) {
    this.solver = solver;
    // the factory of the solver knows the objects of allocation expressions and constants
    this.nodeFactory = solver.getNodeFactory();
    this.solution = solver.getIncrementalAnalysis();
  }

  /**
   * Builds a {@code PointsToAnalysis} over the PAG of {@code solver}. {@link Solver#solve()} is
   * invoked first, unless it was already; an empty PAG is no sign for that, as a program may create
   * no objects.
   */
  static PointsToAnalysis fromSolver(@NonNull Solver solver) {
    solver.solve();
    return new PointsToAnalysis(solver);
  }

  /**
   * Returns the set of allocation sites that {@code value} may point to within {@code
   * containingMethodSig}.
   *
   * <p>For an allocation expression the result is the singleton containing that allocation. For an
   * instance field reference {@code b.f} the result is the union of {@code heap[o, f]} over each
   * {@code o} in {@code reachingObjects(b)}. Values not modeled by the PAG yield an empty set.
   */
  public Set<AllocationNode> reachingObjects(
      @NonNull Value value, @NonNull MethodSignature containingMethodSig) {
    Optional<Node> node = nodeFactory.createNode(value, containingMethodSig);
    return node.map(this::reachingObjectsOfNode).orElse(Collections.emptySet());
  }

  /**
   * Returns the set of allocation sites that the given field of the given objects may point to,
   * i.e. the union of {@code heap[o, field]} over each {@code o} in {@code objects}. Together with
   * {@link #reachingObjects(Value, MethodSignature)}, this follows chains of field accesses such as
   * {@code b.f.g}.
   *
   * <p>In field-based mode ({@code SparkOptions#isIgnoreBaseObjects()}) the field is one global
   * variable, so the result is what it points to, whatever the objects, as in Soot.
   *
   * @param objects the allocation sites whose field is queried
   * @param field the field, also as referenced through a subclass of the class that declares it
   * @return the allocation sites that the field may point to
   */
  public Set<AllocationNode> reachingObjects(
      @NonNull Set<AllocationNode> objects, @NonNull FieldSignature field) {
    FieldSignature declared =
        MemberResolution.resolveField(solver.getView(), field)
            .<FieldSignature>map(SootField::getSignature)
            .orElse(field);
    if (solver.getSparkOptions().isIgnoreBaseObjects()) {
      return solution.view(solution.pointsTo(nodeFactory.globalField(declared)));
    }
    ObjectSet numbers = new ObjectSet();
    for (AllocationNode o : objects) {
      int number = solution.objectIfPresent(o);
      if (number >= 0) {
        numbers.add(number);
      }
    }
    return solution.view(solution.pointsTo(numbers, declared));
  }

  /**
   * Returns the set of PAG vertices (other than the one for {@code value} itself) whose points-to
   * set shares at least one allocation with {@code reachingObjects(value, containingMethodSig)} —
   * i.e. nodes that may refer to a common run-time object.
   */
  public Set<Node> aliases(@NonNull Value value, @NonNull MethodSignature containingMethodSig) {
    Optional<Node> node = nodeFactory.createNode(value, containingMethodSig);
    return node.map(this::aliasesOfNode).orElse(Collections.emptySet());
  }

  /**
   * Returns the set of run-time types that the points-to set of {@code value} may induce within
   * {@code containingMethodSig}.
   */
  public Set<Type> reachingTypes(
      @NonNull Value value, @NonNull MethodSignature containingMethodSig) {
    Optional<Node> node = nodeFactory.createNode(value, containingMethodSig);
    return node.map(this::reachingTypesOfNode).orElse(Collections.emptySet());
  }

  /**
   * Read-only view of the raw PAG-level points-to map. Intended for diagnostics and debugging that
   * needs to walk every PAG vertex; prefer the {@link Value}-based query methods for analysis.
   */
  public Map<Node, Set<AllocationNode>> getPointsToMap() {
    if (pointsTo == null) {
      pointsTo = solution.getPointsTo();
    }
    return pointsTo;
  }

  /**
   * Describes what {@code value} points to within {@code containingMethodSig}, for debugging: a
   * text with one line per object of {@link #reachingObjects(Value, MethodSignature)}.
   */
  public String describe(@NonNull Value value, @NonNull MethodSignature containingMethodSig) {
    Optional<Node> node = nodeFactory.createNode(value, containingMethodSig);
    if (node.isEmpty()) {
      return value + " is not modeled";
    }
    Set<AllocationNode> objects = reachingObjectsOfNode(node.get());
    StringBuilder text = new StringBuilder(FlowExplainer.describe(node.get()));
    text.append(" points to ").append(objects.size()).append(" object(s)");
    for (AllocationNode object : objects) {
      text.append("\n  ").append(FlowExplainer.describe(object));
    }
    return text.toString();
  }

  /**
   * Explains why {@code value} may point to {@code object} within {@code containingMethodSig}, for
   * debugging: the steps that bring the object from where it is created to the value. If there are
   * several ways, this is a shortest one. A {@link FlowStep} can be printed.
   *
   * <p>This has no influence on the cost of the analysis, as the steps are only searched when they
   * are asked for. The first call indexes the whole PAG.
   *
   * @param object one of {@link #reachingObjects(Value, MethodSignature)}
   * @return the steps, which are none for an allocation expression or a constant itself, or empty
   *     if the value does not point to the object
   */
  public Optional<List<FlowStep>> explain(
      @NonNull Value value,
      @NonNull MethodSignature containingMethodSig,
      @NonNull AllocationNode object) {
    return nodeFactory
        .createNode(value, containingMethodSig)
        .flatMap(node -> explainNode(node, object));
  }

  /** As {@link #explain}, for a node of the PAG */
  Optional<List<FlowStep>> explainNode(@NonNull Node node, @NonNull AllocationNode object) {
    if (node instanceof AllocationNode) {
      return node.equals(object) ? Optional.of(List.of()) : Optional.empty();
    }
    if (explainer == null) {
      explainer = new FlowExplainer(solution, solver.getVirtualDispatch());
    }
    return explainer.explain(node, object);
  }

  private Set<AllocationNode> reachingObjectsOfNode(Node node) {
    return node instanceof AllocationNode a
        ? Collections.singleton(a)
        : solution.view(numberedObjects(node));
  }

  private ObjectSet numberedObjects(Node node) {
    if (node instanceof AllocationNode a) {
      ObjectSet single = new ObjectSet();
      int number = solution.objectIfPresent(a);
      if (number >= 0) {
        single.add(number);
      }
      return single;
    }
    if (node instanceof InstanceFieldRefNode ifr) {
      return solution.pointsTo(solution.pointsTo(ifr.getBase()), ifr.getField());
    }
    return solution.pointsTo(node);
  }

  private Set<Node> aliasesOfNode(Node node) {
    ObjectSet targets = numberedObjects(node);
    if (targets.isEmpty()) return Collections.emptySet();
    Set<Node> result = new LinkedHashSet<>();
    Digraph<Node, PAGEdge> pagGraph = solver.getPag().getDelegate();
    for (int vIdx : pagGraph.vertices()) {
      Node candidate = pagGraph.getVertexLabel(vIdx);
      if (!candidate.equals(node) && targets.intersects(numberedObjects(candidate))) {
        result.add(candidate);
      }
    }
    return Collections.unmodifiableSet(result);
  }

  private Set<Type> reachingTypesOfNode(Node node) {
    Set<Type> types = new LinkedHashSet<>();
    for (AllocationNode o : reachingObjectsOfNode(node)) types.add(o.getType());
    return Collections.unmodifiableSet(types);
  }
}
