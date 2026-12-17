package sootup.spark;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import sootup.core.types.Type;
import sootup.spark.test.SparkTestUtil;

/**
 * Compares the solver on random constraints with the textbook algorithm, which applies all
 * constraints until nothing changes.
 */
public class ConstraintSolverTest {

  /** The kinds of constraints that the solver knows */
  private enum Kind {
    OBJECT,
    COPY,
    LOAD,
    STORE
  }

  /** {@code to = from}, {@code to = from.field} or {@code to.field = from} */
  private record Constraint(Kind kind, int from, int to, int field) {}

  private static final int FIELDS = 3;

  /** The type of the class with the name */
  private static Type type(String name) {
    return SparkTestUtil.idFactory.getClassType(name);
  }

  private static final List<Type> TYPES =
      List.of(
          type("DeclaredTypeDispatch$Job"),
          type("DeclaredTypeDispatch$MyJob"),
          type("DeclaredTypeDispatch$OtherJob"),
          type("java.lang.Object"));

  private final TypeFilter filter = new TypeFilter(SparkTestUtil.view, true);

  /**
   * The textbook algorithm: applies all constraints to the whole points-to sets, again and again,
   * until nothing changes. It is slow, but simple enough to be obviously right.
   *
   * @param nodes the declared type of each node
   * @param objects the type of each object
   * @return the points-to set of each node
   */
  private List<Set<Integer>> solveNaively(
      List<Constraint> constraints, List<Type> nodes, List<Type> objects) {
    List<Set<Integer>> pointsTo = new ArrayList<>();
    nodes.forEach(n -> pointsTo.add(new HashSet<>()));
    Map<List<Integer>, Set<Integer>> heap = new HashMap<>();
    boolean changed = true;
    while (changed) {
      changed = false;
      for (Constraint c : constraints) {
        Set<Integer> passed = new HashSet<>();
        switch (c.kind()) {
          case OBJECT -> passed.add(c.from());
          case COPY -> passed.addAll(pointsTo.get(c.from()));
          case LOAD ->
              pointsTo
                  .get(c.from())
                  .forEach(o -> passed.addAll(heap.getOrDefault(List.of(o, c.field()), Set.of())));
          case STORE -> {
            for (int o : pointsTo.get(c.to())) {
              changed |=
                  heap.computeIfAbsent(List.of(o, c.field()), k -> new HashSet<>())
                      .addAll(pointsTo.get(c.from()));
            }
            continue;
          }
        }
        passed.removeIf(o -> !filter.canHold(nodes.get(c.to()), objects.get(o)));
        changed |= pointsTo.get(c.to()).addAll(passed);
      }
    }
    return pointsTo;
  }

  /** The objects of the set */
  private static Set<Integer> elements(ObjectSet set) {
    Set<Integer> elements = new HashSet<>();
    for (int o = set.next(0); o >= 0; o = set.next(o + 1)) {
      elements.add(o);
    }
    return elements;
  }

  /**
   * Solves random problems with both algorithms and compares the points-to sets of all nodes, and
   * the objects that were reported to a call site.
   *
   * <p>The constraints are added in several steps, as during on-the-fly call graph construction,
   * with a comparison after each. The seed in a failure message reproduces the problem.
   *
   * @param mergeCycles whether cycles are merged and equal chunks shared in each step. The solver
   *     only does this by itself for problems that are larger than these.
   */
  @ParameterizedTest(name = "mergeCycles={0}")
  @ValueSource(booleans = {false, true})
  public void sameAsTextbookAlgorithm(boolean mergeCycles) {
    for (int seed = 0; seed < 300; seed++) {
      Random random = new Random(seed);
      ConstraintSolver solver = new ConstraintSolver(filter);
      int nodeCount = 5 + random.nextInt(40);
      List<Type> nodes = new ArrayList<>();
      List<Integer> numbers = new ArrayList<>();
      List<Type> objects = new ArrayList<>();
      List<Set<Integer>> reported = new ArrayList<>();
      for (int i = 0; i < nodeCount; i++) {
        nodes.add(TYPES.get(Math.min(TYPES.size() - 1, random.nextInt(8))));
        numbers.add(solver.newNode(nodes.get(i)));
        reported.add(new HashSet<>());
      }
      for (int i = 0; i < 10; i++) {
        objects.add(TYPES.get(random.nextInt(TYPES.size())));
        assertEquals(i, solver.objects().newObject(objects.get(i), false));
      }
      List<Constraint> constraints = new ArrayList<>();
      for (int step = 0; step < 4; step++) {
        for (int i = 0; i < nodeCount / 2; i++) {
          Kind kind =
              List.of(Kind.OBJECT, Kind.COPY, Kind.COPY, Kind.COPY, Kind.LOAD, Kind.STORE)
                  .get(random.nextInt(6));
          Constraint c =
              new Constraint(
                  kind,
                  random.nextInt(kind == Kind.OBJECT ? objects.size() : nodeCount),
                  random.nextInt(nodeCount),
                  random.nextInt(FIELDS));
          constraints.add(c);
          int to = numbers.get(c.to());
          switch (kind) {
            case OBJECT -> solver.addObject(to, c.from());
            case COPY -> solver.addCopy(numbers.get(c.from()), to);
            case LOAD -> solver.addLoad(numbers.get(c.from()), c.field(), to);
            case STORE -> solver.addStore(to, c.field(), numbers.get(c.from()));
          }
        }
        int site = random.nextInt(nodeCount);
        solver.addCallSite(numbers.get(site), site);
        if (mergeCycles) {
          // what large problems do from time to time while they are solved
          solver.mergeCycles();
          solver.shareEqualChunks();
        }
        solver.propagate();
        solver.reportReceivers(
            (sites, news) -> {
              for (int i = 0; i < sites.size(); i++) {
                reported.get(sites.get(i)).addAll(elements(news));
              }
            });
        List<Set<Integer>> expected = solveNaively(constraints, nodes, objects);
        for (int i = 0; i < nodeCount; i++) {
          assertEquals(expected.get(i), elements(solver.pointsTo(numbers.get(i))), "seed " + seed);
          if (i == site) {
            assertEquals(expected.get(i), reported.get(i), "receiver, seed " + seed);
          }
        }
      }
    }
  }
}
