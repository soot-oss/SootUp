# Body Interceptors
BodyInterceptors are applied to each `Body` *now by default, if not overridden in the used AnalysisInputLocations*.
The BodyInterceptors exist to to improve and normalize the raw Jimple that was generated in an earlier step.
The "raw" generated Jimple from the Bytecodefrontend needs a lot improvements - deficits of raw Jimple are:

- Java Variables with that are compiled to the same Local index, but from different scopes inside the method are mapped to the same Local. The Localsplitter takes care of splitting these Locals that are semantically different, into two seperate Local instances. 
- The Conversion from a stack-machine to a register-machine creates leftover assignments - handled/inlined/removed by the Aggregator, CopyPropagator. They inline unnecessary Assignments.
- As the previous BodyTransformers could optimize code that leads to unused assignments etc - The DeadAssignmentEliminator keeps the ControlFlowGraph clean from unused/dead Assignments.
- The Locals we get from the Java bytecode are typically untyped. Therefore we have to augment the Local types which is done by the TypeAssigner.
- t.b.c.

Optimizations (method scope)

- ConditionalBranchFolder: removes tautologic ifs that are always true/false - if we can determine it in the scope of the method.
- EmptySwitchEliminator: removes switches that are not really switching
- ConstantPropagatorAndFolder: calculates constant values before runtime
- CastAndReturnInliner: Removes merging flows to a single return
- UnreachableCodeEliminator: speaks for itself.
- TrapTightener

Standardize Jimple appearance

- LocalNameStandardizer: numbers Locals with the scheme: type-initial + number of type occurence 

!!! info "Soot Equivalent"
    [BodyTransformer](https://github.com/soot-oss/soot/blob/develop/src/main/java/soot/BodyTransformer.java)


## LocalSplitter

LocalSplitter is a`BodyInterceptor`that attempts to identify and separate uses of a local variable (as definition) that are independent of each other by renaming local variables.


Example 1: 

![LocalSplitter Example_1](assets/figures/LocalSplitter%20Example_1.png)

As shown in the example above, the local variable`l1`is defined twice. It can be split up into two new local variables: `l1#1` and `l1#2` because the both definitions are independent of each other. 



Look for foldable navigation and tabs for showing old vs new


Example 2:

![LocalSplitter Example_2](assets/figures/LocalSplitter%20Example_2.png)

In the second example, the local variable`l2`is defined thrice. But it cannot be split up into three new local variables as in the first example, because its definitions in the if-branches are not independent of each other. Therefore, it can only be split up into two local variables as shown in the figure.



## LocalPacker

LocalPacker is a`BodyInterceptor`that attempts to minimize the number of local variables which are used in body by reusing them, when it is possible. It corresponds to the inverse body transformation of LocalSplitter. Note: Every local variable's type should be assigned before running LocalPacker.

Example:

![LocalPacker Example](assets/figures/LocalPacker%20Example.png)

In the given example above, the local variables`l1`,`l3`are summarized to be one local variable`l1`, because they have the same type without interference with each other. Likewise, the local variables`l2`,`l4`and`l5`are summarized to be another local variable`l2`. Although the local variable`l0`doesn't interfere any other local variables, it cannot be summed up with other local variables because of its distinctive type.



## TrapTightener

TrapTightener is a`BodyInterceptor`that removes exceptional flows which can not occur at runtime and thereby shrinks the protected areas covered by the Traps of a Body. An exceptional flow of a`Stmt`to a handler catching`T`is removed if no exception the`Stmt`might throw can be caught as`T`. Trap handlers which become unreachable are removed afterwards.

Example:

![TrapTightener Example](assets/figures/TrapTightener%20Example.png)

We assume in the example above that only the`Stmt`:`l2 := 2`might throw an exception caught by the`Trap`which is labeled with`label3`. In the jimple body before running the TrapTightener, the protected area covered by the Trap contains three`Stmts`:`l1 := 1; l2 := 2; l2 := 3`. But an exception could only arise at the`Stmt`:`l2 := 2`. After running the TrapTightener, the protected area contains only the`Stmt`that might throw an exception, namely the`Stmt`:`l2 := 2`.

The exceptions a`Stmt`might throw are inferred intraprocedurally: an invocation might throw any exception, and as every`Stmt`might throw a`VirtualMachineError`, flows to catch-all handlers (e.g. the ones releasing the monitor of a`synchronized`block) are always kept. Unlike Soot, which only shrinks the beginning and the end of a protected area, SootUp derives Traps from the exceptional flows of the`ControlFlowGraph`. So a non-throwing`Stmt`in the middle of a protected area is excluded as well, which splits the Trap.

## EmptySwitchEliminator

EmptySwitchEliminator is a`BodyInterceptor`that removes empty switch statements which contain only the default case.

Example: 

![EmptySwitchEliminator Example](assets/figures/EmptySwitchEliminator%20Example.png)

As shown in the example above, the switch statement in the jimple body always takes the default action. After running EmptySwitchEliminator, the switch statement is replaced with a`GotoStmt`to the default case.



## UnreachableCodeEliminator

UnreachableCodeEliminator is a`BodyInterceptor`that removes all unreachable statements.

Example: 

![UnreachableCodeEliminator Example](assets/figures/UnreachableCodeEliminator%20Example.png)

Obviously, the code segment`l2 = 2; l3 = 3;`is unreachable. It will be removed after running the UreachableCodeEliminator.



## CopyPropagator

CopyPropagator is a `BodyInterceptor` that supports copy propagation and constant propagation.

!!! abstract "CopyPropagator"

    "Definition 3[Copy Propagation]: The use of a variable y in the statement z=x+y occurring at a point
    p can be replaced by a variable w if every path from the entry node to point p contains the same
    definition y=w, for the variable y, and after the definition prior to reaching p, there is no redefinition to
    the variable y and no redefinition to the variable w."

    [Sreekala, S. K. and Vineeth Kumar Paleri. “Copy Propagation subsumes Constant Propagation.” ArXiv abs/2207.03894 (2022): n. pag.](https://arxiv.org/pdf/2207.03894)



Example for global copy propagation:

![UnreachableCodeEliminator Example](assets/figures/CopyPropagator%20Example_1.png)

Consider a code segment in the following form: 

```
a = b;
...
c = use(a); // a, b, c are local variables
```

According to the copy propagation's definition, the statement`c = use(a)`can be replaced with`c = use(b)`iff both conditions are met: 

* `a`is defined only one time on all the paths from`a = b`to`c = use(a)`.
* There are no definitions of`b`on any path from`a = b`to`c = use(a)`.

In the example for global copy propagation, the first used`l1`is replaced with`l0`, but the second used`l1`cannot be replaced with`l3`, because the second condition is not satisfied.

Example for constant propagation:

![CopyPropagator Example_1](assets/figures/CopyPropagator%20Example_2.png)

Constant propagation is similar to copy propagation. Consider a code segment in the following form:

```
a = const;
...
b = use(a); // a, b are local variables, const is a constant
```

After perfoming the constant propagation, the statement`b = use(a)`can be replaced with`b = use(const)`iff`a`is not redefined on any of the paths from`a = const`to`b = use(a)`.

Therefore, the first used`l1`in the second example can be replaced with the constant`1`, but the second used`l1`cannot be replaced with the constant`2`, because`l1`is redefined on the path from`l1 = 2`to`l4 = use(l1)`.  However, it can be replaced with local variable`l2`, because the both conditions of copy propagation are met. 

## LocalNameStandardizer

LocalNameStandardizer is a`BodyInterceptor`that assigns a generic name to each local variable. Firstly, it will sort the local variables' order alphabetically by the string representation of their type. If there are two local variables with the same type, then the LocalNameStandardizer will use the sequence of their occurrence in jimple body to determine their order.  Each assigned name consists of two parts:

* A letter to imply the local variable's type
* A digit to imply the local variable's order

The following table shows the letter corresponding to each type:

| Type of Local Variable | Letter |
| :---------------: | :---------: |
|        boolean    |      z      |
|          byte     |      b      |
|         short     |      s      |
|          int      |      i      |
|          long     |      l      |
|         float     |      f      |
|         double    |      d      |
| char | c |
| null | n |
| unknown | e |
| reference | r |


## StaticSingleAssignmentFormer

StaticSingleAssignmentFormer is a`BodyInterceptor`that transforms jimple body into SSA form, so that each local variable is assigned exactly once and defined before its first use.

Example:

![SSA Example_1](assets/figures/SSA%20Example_1.png)

![SSA Example_2](assets/figures/SSA%20Example_2.png)

In the given example, the StaticSingleAssignmentFormer assigns each`IdentityStmt`and`AssignStmt`to a new local variable . And each use uses the local variable which is most recently defined. Sometimes, it is impossible to determine the most recently defined local variable for a use in a join block. In this case, the StaticSingleAssignmentFormer will insert a`PhiStmt`in the front of the join block to merge all most recently defined local variables and assign them a new local variable.

## Order of the interceptors

The interceptors run in the order of the list given to the input location. Some of them only work, or only work well, on a body that earlier interceptors have prepared.

The default list for Java bytecode (`BytecodeBodyInterceptors.Default`):

```
NopEliminator → EmptySwitchEliminator → CastAndReturnInliner → LocalSplitter → Aggregator
  → CopyPropagator → ConstantPropagatorAndFolder → TypeAssigner
```

The default list for dex code (`DexBodyInterceptors.Default`):

```
LocalSplitter → DexSharedConstantSplitter → DexNumberTranformer → DexNullTransformer
  → DexArrayIndexConstantInliner
```

What the interceptors expect of the body they get:

| Interceptor | Expects | Otherwise |
|---|---|---|
| `Aggregator` | split locals (`LocalSplitter`) | it inlines only a local with a single definition and a single use in the whole body, so it leaves a local alone whose slot is reused |
| `CopyPropagator` | a definition that reaches every use of a local | it throws an `IllegalStateException`. Dead code can contain such uses, e.g. the exception handlers that `dx` leaves for try-with-resources: run `UnreachableCodeEliminator` before it when adding the bytecode interceptors to the dex ones |
| `DexNumberTranformer`, `DexNullTransformer` | split locals | dex code reuses a register for values of different types, and they decide per local whether its constants are floats or nulls |
| `ConstantPropagatorAndFolder`, `CopyPropagator` on dex code | `DexNumberTranformer` and `DexNullTransformer` before them | constants still hold the int bits of a float, and folding computes with them as ints |
| `TypeAssigner` | the locals that the other interceptors leave | it types the locals that exist when it runs and adds the casts the typing needs |
| `TrapTightener` | typed locals (`TypeAssigner`) | a `throw` of an untyped local is taken to throw any `Throwable`, so fewer exceptional flows are removed. It removes the handlers that become unreachable itself |
| `LocalPacker`, `LocalNameStandardizer` | typed locals (`TypeAssigner`) | they group and name the locals by their type |

`InvokeDynamicDesugarer`, which is not in the default lists, has no such requirement: it takes the types of the values it concatenates from the signature of the `invokedynamic` call.

### Example: `Aggregator` needs split locals

javac gives `a` and `b` one slot, and `c` and `d` another, which become the locals `l1` and `l2` (`l0` is the parameter `p`):

```java
static void reusedSlots(int p) {
  { int a = p + 1; int c = a; g(c); }
  { int b = p + 2; int d = b; g(d); }
}
```

=== "Aggregator only"

    `l1` and `l2` have two definitions each, so the copies stay:

    ```
    l1 = l0 + 1;
    l2 = l1;
    staticinvoke <Examples: void g(int)>(l2);
    l1 = l0 + 2;
    l2 = l1;
    staticinvoke <Examples: void g(int)>(l2);
    ```

=== "LocalSplitter"

    The two definitions of `l1` are independent, as are the two of `l2`, so each gets its own local: `l1#0` and `l2#0` for the first block, `l1#1` and `l2#1` for the second:

    ```
    l1#0 = l0 + 1;
    l2#0 = l1#0;
    staticinvoke <Examples: void g(int)>(l2#0);
    l1#1 = l0 + 2;
    l2#1 = l1#1;
    staticinvoke <Examples: void g(int)>(l2#1);
    ```

=== "LocalSplitter, then Aggregator"

    Now `l1#0` and `l1#1` each have one definition and one use, so the `Aggregator` moves each definition's right-hand side into the copy that uses it, and removes the definition:

    ```
    l2#0 = l0 + 1;
    staticinvoke <Examples: void g(int)>(l2#0);
    l2#1 = l0 + 2;
    staticinvoke <Examples: void g(int)>(l2#1);
    ```

### Example: `TrapTightener` needs typed locals

```java
static void rethrow() {
  try {
    try { g(0); } catch (IllegalStateException e) { throw e; }
  } catch (ArithmeticException e) {
    g(1);
  }
}
```

=== "TrapTightener before TypeAssigner"

    The caught exception `$stack2` is still untyped, and the local `l0#1` that rethrows it is only known as a `Throwable`. A `Throwable` may be an `ArithmeticException`, so the `throw` keeps its flow to that handler, through the trap below:

    ```
    unknown $stack2;
    java.lang.Throwable l0#1;
    ...
      label3:
        $stack2 := @caughtexception;
        l0#1 = $stack2;
      label4:
        throw l0#1;
      label5:
        $stack1 := @caughtexception;
    ...
     catch java.lang.ArithmeticException from label4 to label5 with label5;
    ```

=== "TypeAssigner"

    `TypeAssigner` on its own types both locals as `IllegalStateException`, but keeps every trap, including the one that covers the `throw`:

    ```
    java.lang.IllegalStateException $stack2, l0#1;
    ...
      label5:
        $stack2 := @caughtexception;
        l0#1 = $stack2;
        throw l0#1;
      label6:
    ...
     catch java.lang.ArithmeticException from label5 to label6 with label3;
    ```

=== "TrapTightener after TypeAssigner"

    Run after `TypeAssigner`, `TrapTightener` sees that `l0#1` is an `IllegalStateException`, which no `ArithmeticException` handler catches, and removes that trap:

    ```
    java.lang.IllegalStateException $stack2, l0#1;
    ...
      label3:
        $stack2 := @caughtexception;
        l0#1 = $stack2;
        throw l0#1;
      label4:
        $stack1 := @caughtexception;
    ...
    ```
