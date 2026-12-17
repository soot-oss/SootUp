# Spark Call Graphs

[Spark](https://plg.uwaterloo.ca/~olhotak/pubs/thesis-olhotak-msc.pdf) is a context-insensitive,
field-sensitive, Andersen-style points-to analysis. It builds a *pointer assignment graph* (PAG) from
the reachable methods and propagates allocation sites through it. Spark can be used in two ways:

- **On the fly**: the call graph grows together with the points-to sets. A virtual call is only
  resolved to the run-time types of the objects its receiver may point to. This gives the precise call
  graph from the [tutorial's comparison](callgraphs.md#the-running-example).
- **CHA-seeded** (the default): Spark computes points-to sets on a CHA call graph that is built up
  front. The call graph you get back is that CHA graph without the virtual calls that none of the
  receiver's objects dispatch to. The points-to sets can be less precise than on the fly, since
  objects also flow through calls that only CHA has.

Start with the [call graph tutorial](callgraphs.md) for the shared options. For context-sensitive
analyses, see [Qilin](qilin.md).

## Dependencies

=== "Maven"

    ```maven
    <dependency>
        <groupId>org.soot-oss</groupId>
        <artifactId>sootup.spark</artifactId>
        <version>{{ git_latest_release }}</version>
    </dependency>
    ```

=== "Gradle"

    ```groovy
    compile "org.soot-oss:sootup.spark:{{ git_latest_release }}"
    ```

## Building via `CallGraphConfig`

=== "On the fly"

    ```java
    --8<-- "sootup.examples/src/test/java/sootup/examples/callgraph/CallGraphComparisonTest.java:spark"
    ```

=== "CHA-seeded (default)"

    ```java
    --8<-- "sootup.examples/src/test/java/sootup/examples/callgraph/SparkCallGraphTest.java:cha-seeded"
    ```

The shared settings `callResolver`, `virtualCallResolver`, `seedEntryPointClinits`, `reflectionModel`
and `dynamicInvokeResolver` apply in both modes: with CHA seeding, they configure the CHA graph; on the
fly, they configure the call graph that grows.

## `SparkOptions`

Every option, with its default:

```java
--8<-- "sootup.examples/src/test/java/sootup/examples/callgraph/SparkCallGraphTest.java:options"
```

| Option | Default | Effect |
|---|---|---|
| `onFlyCallGraph` | `false` | Build the call graph together with the points-to sets instead of narrowing a CHA graph afterwards. Analyzes fewer methods, more precise points-to sets |
| `ignoreBaseObjects` | `false` | Field-based analysis: `a.f` and `b.f` are the same node, no matter what `a` and `b` point to. Cheaper, less precise |
| `typesForSites` | `false` | One abstract object per *type* instead of per `new` statement. Smaller points-to sets, less precise |
| `simpleEdgesBidirectional` | `false` | Make assignment edges bidirectional, which turns the analysis into a unification-based (Steensgaard-style) one. Cheaper, much less precise |
| `parmsAsFields` | `false` | *Not implemented yet, no effect.* In Soot: model parameters as field-reference nodes |
| `returnsAsFields` | `false` | *Not implemented yet, no effect.* In Soot: model return values as field-reference nodes |
| `mergeStringBuffer` | `true` | *Not implemented yet, no effect.* In Soot: one abstract object for all `StringBuffer`/`StringBuilder` allocations |
| `simulateNatives` | `true` | *Not implemented yet, no effect.* In Soot: model the effects of JDK native methods. Qilin does model them |

Soot's `simplify-sccs` has no counterpart: Spark always merges the variables of a cycle of
assignments (a strongly connected component of the pointer assignment graph), as they have equal
points-to sets.

For example, with one abstract object per type:

```java
--8<-- "sootup.examples/src/test/java/sootup/examples/callgraph/SparkCallGraphTest.java:types-for-sites"
```

In the running example, this makes no difference, since every class is instantiated only once.

`SparkOptions.vta()` combines `ignoreBaseObjects` and `typesForSites` with a CHA-seeded graph, like
Soot's `vta` option (Variable Type Analysis).

## The `Spark` facade: points-to sets

To get the points-to analysis as well as the call graph, use `Spark.builder()`:

```java
--8<-- "sootup.examples/src/test/java/sootup/examples/callgraph/SparkCallGraphTest.java:facade"
```

`PointsToAnalysis` answers queries for a `Value` in a method:

```java
--8<-- "sootup.examples/src/test/java/sootup/examples/callgraph/SparkCallGraphTest.java:points-to"
```

| Query | Result |
|---|---|
| `reachingObjects(value, method)` | the allocation sites (`AllocationNode`s) `value` may point to |
| `reachingTypes(value, method)` | the run-time types of those objects |
| `aliases(value, method)` | the PAG nodes that may point to a common object |
| `getPointsToMap()` | the raw PAG node → allocation sites map, for debugging |
| `describe(value, method)` | a readable text with the objects `value` may point to, for debugging |
| `explain(value, method, object)` | the steps that bring `object` from where it is created to `value`, for debugging |

`spark.getPag()` gives access to the pointer assignment graph itself. `PAGVisualizer` can render it.
`getPag().getDelegate()` gives a copy of it as a graph, whose edges are labeled by their `EdgeType`:
`ALLOCATION`, `ASSIGNMENT`, `STORE`, `LOAD`, and, on the fly, `RECEIVER` for the edge from the receiver
of a virtual call to `this` of a target. A `RECEIVER` edge only passes on the objects that run this
target.

### Why does a variable point to an object?

`explain` gives a shortest way of the object to the variable as a list of `FlowStep`s. Each is an edge of
the pointer assignment graph:

```java
--8<-- "sootup.examples/src/test/java/sootup/examples/callgraph/SparkCallGraphTest.java:explain"
```

If the object passes through a field, there is one step for the store and one for the load, and both
name the object that has the field. The steps are only searched when you ask for them, so they don't make
the analysis slower.

### Objects

An abstract object stands for all run-time objects of one allocation site: a `new` expression, a lambda
or method reference, or a constant. Equal constants are the same object, wherever they occur, as in Java:
all occurrences of `"a"` are one object, and so are all occurrences of `A.class`. Such an object
belongs to no method: its containing method is the global scope. Their methods are called like those
of other objects, e.g. `A.class.cast(o)`.

Variables only hold objects that fit their declared type. If a supertype of an object's class is not in
the view, Spark assumes that the object fits, unless the classes that are known rule it out.

On the fly, only those objects reach `this` of a method that really run the method: if the receiver of
`x.m()` may be an `A`, or a `B` that overrides `m()`, the `B` doesn't become `this` in `A.m()`.

### Using your own call graph

In the default mode, you can pass a call graph you have already built, e.g. a CHA graph with your own
`<clinit>` or scoping settings:

```java
--8<-- "sootup.examples/src/test/java/sootup/examples/callgraph/SparkCallGraphTest.java:facade-own-cg"
```

!!! warning "Use the same reflection model and invokedynamic resolver"

    Build the call graph with the same `ReflectionModel` and `DynamicInvokeResolver` instances that
    you give to Spark. Otherwise the reflective and invokedynamic edges in the graph won't match the
    PAG. `callGraph(...)` is ignored (with a warning) when `onFlyCallGraph` is `true`.

Next: [Qilin](qilin.md) · [CHA & RTA](callgraph-cha-rta.md) · back to the [tutorial](callgraphs.md)
