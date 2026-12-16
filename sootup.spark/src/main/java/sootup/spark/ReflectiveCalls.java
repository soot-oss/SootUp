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
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Stream;
import org.jspecify.annotations.NonNull;
import sootup.callgraph.CallGraph;
import sootup.callgraph.MethodLookup;
import sootup.callgraph.scope.CallFilter;
import sootup.core.IdentifierFactory;
import sootup.core.jimple.common.Immediate;
import sootup.core.jimple.common.Local;
import sootup.core.jimple.common.Value;
import sootup.core.jimple.common.constant.IntConstant;
import sootup.core.jimple.common.constant.NullConstant;
import sootup.core.jimple.common.constant.StringConstant;
import sootup.core.jimple.common.expr.AbstractInstanceInvokeExpr;
import sootup.core.jimple.common.expr.AbstractInvokeExpr;
import sootup.core.jimple.common.expr.JNewArrayExpr;
import sootup.core.jimple.common.ref.JArrayRef;
import sootup.core.jimple.common.stmt.AbstractDefinitionStmt;
import sootup.core.jimple.common.stmt.InvokableStmt;
import sootup.core.jimple.common.stmt.JAssignStmt;
import sootup.core.jimple.common.stmt.Stmt;
import sootup.core.model.Body;
import sootup.core.model.SootClass;
import sootup.core.model.SootMethod;
import sootup.core.signatures.FieldSignature;
import sootup.core.signatures.MethodSignature;
import sootup.core.signatures.MethodSubSignature;
import sootup.core.typehierarchy.TypeHierarchy;
import sootup.core.types.ClassType;
import sootup.core.types.NullType;
import sootup.core.types.PrimitiveType;
import sootup.core.types.ReferenceType;
import sootup.core.types.Type;
import sootup.core.views.View;
import sootup.spark.node.AllocationNode;
import sootup.spark.node.Node;
import sootup.spark.node.ValueToNodeConversionVisitor;

/**
 * Resolves reflective calls with the objects that reach them during on-the-fly call graph
 * construction (see {@link SparkOptions#isTypesForInvoke()}), like Soot's {@code types-for-invoke}:
 *
 * <p>Only reflective calls in application classes are resolved.
 *
 * <ul>
 *   <li>{@code Class.forName} with a constant class name and {@code Object.getClass} yield the
 *       {@code Class} object of the class, see {@link
 *       ValueToNodeConversionVisitor#classObject(IdentifierFactory, ClassType)}.
 *   <li>{@code Class.newInstance} instantiates the classes whose {@code Class} objects reach the
 *       receiver and calls their constructor without parameters.
 *   <li>{@code Method.invoke} calls the public instance methods of the receiver objects' types
 *       whose parameters fit the argument array: its possible sizes, if it is created with a
 *       constant size in the calling method, and the types of the objects in it.
 * </ul>
 */
class ReflectiveCalls {

  private enum Kind {
    FOR_NAME,
    GET_CLASS,
    NEW_INSTANCE,
    METHOD_INVOKE
  }

  private record Site(Kind kind, MethodSignature method, Body body, InvokableStmt stmt) {}

  /** The site of an object created by {@code Class.newInstance}. */
  private record NewInstanceSite(InvokableStmt stmt, ClassType type) {}

  private final View view;
  private final IdentifierFactory identifierFactory;
  private final TypeHierarchy typeHierarchy;
  private final MethodLookup methodLookup;
  private final ClassType objectType;
  private final NodeFactory nodeFactory;
  private final IncrementalPointsToAnalysis pta;
  private final OnTheFlyCallGraph callGraph;
  private final Function<ClassType, List<MethodSignature>> staticInitializers;
  private final FieldSignature arrayElementField;

  private final List<Site> sites = new ArrayList<>();

  /** The targets that have been added for each reflective call stmt. */
  private final Map<InvokableStmt, Set<MethodSignature>> calls = new IdentityHashMap<>();

  ReflectiveCalls(
      View view,
      NodeFactory nodeFactory,
      IncrementalPointsToAnalysis pta,
      MethodLookup methodLookup,
      OnTheFlyCallGraph callGraph,
      Function<ClassType, List<MethodSignature>> staticInitializers) {
    this.view = view;
    this.identifierFactory = view.getIdentifierFactory();
    this.typeHierarchy = view.getTypeHierarchy();
    this.methodLookup = methodLookup;
    this.objectType = identifierFactory.getClassType("java.lang.Object");
    this.nodeFactory = nodeFactory;
    this.pta = pta;
    this.callGraph = callGraph;
    this.staticInitializers = staticInitializers;
    this.arrayElementField = ValueToNodeConversionVisitor.arrayElementField(identifierFactory);
  }

  /**
   * Records the reflective calls of the given method that has become reachable. Like Soot, only the
   * reflective calls in application classes are resolved: the library's own reflection would make
   * large parts of the library reachable.
   */
  void collect(
      @NonNull MethodSignature method, @NonNull Body body, @NonNull CallFilter callFilter) {
    if (!view.getClass(method.getDeclClassType())
        .map(SootClass::isApplicationClass)
        .orElse(false)) {
      return;
    }
    for (Stmt stmt : body.getStmts()) {
      if (!stmt.isInvokableStmt()) {
        continue;
      }
      InvokableStmt invokableStmt = stmt.asInvokableStmt();
      Optional<AbstractInvokeExpr> invokeExpr = invokableStmt.getInvokeExpr();
      if (invokeExpr.isEmpty() || !callFilter.resolves(invokableStmt)) {
        continue;
      }
      kindOf(invokeExpr.get())
          .ifPresent(kind -> sites.add(new Site(kind, method, body, invokableStmt)));
    }
  }

  private static Optional<Kind> kindOf(AbstractInvokeExpr expr) {
    MethodSignature sig = expr.getMethodSignature();
    String declaringClass = sig.getDeclClassType().getFullyQualifiedName();
    String subSignature = sig.getSubSignature().toString();
    if (declaringClass.equals("java.lang.Class")
        && (subSignature.equals("java.lang.Class forName(java.lang.String)")
            || subSignature.equals(
                "java.lang.Class forName(java.lang.String,boolean,java.lang.ClassLoader)"))) {
      return Optional.of(Kind.FOR_NAME);
    }
    // the compiler may refer to getClass() via the static type of the receiver
    if (expr instanceof AbstractInstanceInvokeExpr
        && subSignature.equals("java.lang.Class getClass()")) {
      return Optional.of(Kind.GET_CLASS);
    }
    if (declaringClass.equals("java.lang.Class")
        && subSignature.equals("java.lang.Object newInstance()")) {
      return Optional.of(Kind.NEW_INSTANCE);
    }
    if (declaringClass.equals("java.lang.reflect.Method")
        && subSignature.equals("java.lang.Object invoke(java.lang.Object,java.lang.Object[])")) {
      return Optional.of(Kind.METHOD_INVOKE);
    }
    return Optional.empty();
  }

  /**
   * Resolves the recorded reflective calls with the current points-to sets.
   *
   * @return whether new call graph or PAG edges have been added
   */
  boolean resolve() {
    boolean changed = false;
    for (Site site : sites) {
      changed |=
          switch (site.kind()) {
            case FOR_NAME -> resolveForName(site);
            case GET_CLASS -> resolveGetClass(site);
            case NEW_INSTANCE -> resolveNewInstance(site);
            case METHOD_INVOKE -> resolveMethodInvoke(site);
          };
    }
    return changed;
  }

  private boolean resolveForName(Site site) {
    Value className = site.stmt().getInvokeExpr().get().getArg(0);
    Optional<Node> lhs = lhsNode(site);
    if (!(className instanceof StringConstant constant) || lhs.isEmpty()) {
      return false;
    }
    ClassType classType = identifierFactory.getClassType(constant.getValue());
    if (view.getClass(classType).isEmpty()) {
      return false;
    }
    boolean changed =
        pta.addEdge(
            ValueToNodeConversionVisitor.classObject(identifierFactory, classType), lhs.get());
    // loading a class initializes it
    for (MethodSignature clinit : staticInitializers.apply(classType)) {
      changed |= addCall(site, clinit);
    }
    return changed;
  }

  private boolean resolveGetClass(Site site) {
    Optional<Node> lhs = lhsNode(site);
    Optional<Node> receiver = receiverNode(site);
    if (lhs.isEmpty() || receiver.isEmpty()) {
      return false;
    }
    boolean changed = false;
    for (AllocationNode object : Set.copyOf(pta.reachingObjects(receiver.get()))) {
      if (object.getType() instanceof ClassType type) {
        changed |=
            pta.addEdge(
                ValueToNodeConversionVisitor.classObject(identifierFactory, type), lhs.get());
      }
    }
    return changed;
  }

  private boolean resolveNewInstance(Site site) {
    Optional<Node> lhs = lhsNode(site);
    Optional<Node> receiver = receiverNode(site);
    if (lhs.isEmpty() || receiver.isEmpty()) {
      return false;
    }
    boolean changed = false;
    for (AllocationNode classObject : Set.copyOf(pta.reachingObjects(receiver.get()))) {
      Optional<ClassType> represented = ValueToNodeConversionVisitor.representedClass(classObject);
      if (represented.isEmpty()) {
        continue;
      }
      ClassType type = represented.get();
      Optional<? extends SootClass> sootClass = view.getClass(type);
      if (sootClass.isEmpty() || sootClass.get().isAbstract() || sootClass.get().isInterface()) {
        continue;
      }
      AllocationNode object =
          nodeFactory.allocation(type, site.method(), new NewInstanceSite(site.stmt(), type));
      changed |= pta.addEdge(object, lhs.get());

      MethodSignature constructor =
          identifierFactory.getMethodSignature(type, "<init>", "void", List.of());
      Optional<? extends SootMethod> constructorMethod = view.getMethod(constructor);
      if (constructorMethod.isPresent()) {
        changed |= addCall(site, constructor);
        Optional<Node> thisNode = thisNode(constructorMethod.get());
        if (thisNode.isPresent()) {
          changed |= pta.addEdge(object, thisNode.get());
        }
      }
    }
    return changed;
  }

  private boolean resolveMethodInvoke(Site site) {
    AbstractInvokeExpr invokeExpr = site.stmt().getInvokeExpr().get();
    Value receiverValue = invokeExpr.getArg(0);
    Value arguments = invokeExpr.getArg(1);
    if (!(receiverValue instanceof Local)) {
      return false;
    }
    Optional<Node> receiver = nodeFactory.createNode(receiverValue, site.method());
    if (receiver.isEmpty()) {
      return false;
    }

    // what we know about the argument array
    Optional<Set<Integer>> sizes = argumentArraySizes(site, arguments);
    Set<Type> argumentTypes = new HashSet<>();
    if (arguments instanceof Local) {
      Optional<Node> argumentsNode = nodeFactory.createNode(arguments, site.method());
      if (argumentsNode.isPresent()) {
        Map<IncrementalPointsToAnalysis.HeapKey, Set<AllocationNode>> heap = pta.getHeap();
        for (AllocationNode array : Set.copyOf(pta.reachingObjects(argumentsNode.get()))) {
          Set<AllocationNode> elements =
              heap.get(new IncrementalPointsToAnalysis.HeapKey(array, arrayElementField));
          if (elements != null) {
            elements.forEach(element -> argumentTypes.add(element.getType()));
          }
        }
      }
      // Without objects in the array, e.g. because the arguments come from outside the program,
      // the static types of the values that the calling method stores into it are used, like
      // Soot's types-for-invoke
      if (argumentTypes.isEmpty()) {
        argumentTypes.addAll(storedArgumentTypes(site, (Local) arguments));
      }
    }

    boolean changed = false;
    Set<ClassType> receiverTypes = new LinkedHashSet<>();
    for (AllocationNode object : Set.copyOf(pta.reachingObjects(receiver.get()))) {
      if (object.getType() instanceof ClassType type) {
        receiverTypes.add(type);
      }
    }
    for (ClassType receiverType : receiverTypes) {
      for (SootMethod target : candidates(receiverType, sizes, argumentTypes)) {
        changed |= addCall(site, target.getSignature());
        changed |= bindReflectiveCall(site, receiver.get(), arguments, target);
      }
    }
    return changed;
  }

  /**
   * The static types of the values that the calling method stores into the given argument array of
   * a {@code Method.invoke} call. {@code null} values have the null type.
   */
  private Set<Type> storedArgumentTypes(Site site, Local arguments) {
    Set<Type> types = new HashSet<>();
    for (Stmt stmt : site.body().getStmts()) {
      if (stmt instanceof JAssignStmt assign
          && assign.getLeftOp() instanceof JArrayRef arrayRef
          && arrayRef.getBase().equals(arguments)) {
        Value value = assign.getRightOp();
        types.add(value instanceof NullConstant ? NullType.getInstance() : value.getType());
      }
    }
    return types;
  }

  /**
   * The possible sizes of the argument array of a {@code Method.invoke} call, or empty if they are
   * not known: the sizes of the arrays that the calling method creates with constant sizes.
   */
  private Optional<Set<Integer>> argumentArraySizes(Site site, Value arguments) {
    if (arguments instanceof NullConstant) {
      return Optional.of(Set.of(0));
    }
    if (!(arguments instanceof Local local)) {
      return Optional.empty();
    }
    Set<Integer> sizes = new HashSet<>();
    for (Stmt def : local.getDefsForLocalUse(site.body().getControlFlowGraph(), site.stmt())) {
      Value definition = ((AbstractDefinitionStmt) def).getRightOp();
      if (definition instanceof JNewArrayExpr newArray
          && newArray.getSize() instanceof IntConstant size) {
        sizes.add(size.getValue());
      } else if (definition instanceof NullConstant) {
        sizes.add(0);
      } else {
        return Optional.empty();
      }
    }
    return sizes.isEmpty() ? Optional.empty() : Optional.of(sizes);
  }

  /**
   * The methods that {@code Method.invoke} may call on a receiver of the given class with the given
   * arguments: for each public instance method that the class declares or inherits from its
   * superclasses and superinterfaces, except those of {@code java.lang.Object}, the method that
   * virtual dispatch selects for the receiver.
   */
  private List<SootMethod> candidates(
      ClassType receiverType, Optional<Set<Integer>> sizes, Set<Type> argumentTypes) {
    Set<MethodSubSignature> subSignatures = new LinkedHashSet<>();
    // the receiver's class, its superclasses and its superinterfaces
    Stream.concat(
            Stream.concat(Stream.of(receiverType), typeHierarchy.superClassesOf(receiverType)),
            typeHierarchy.implementedInterfacesOf(receiverType))
        .filter(type -> !type.equals(objectType))
        .flatMap(type -> view.getClass(type).stream())
        .flatMap(clazz -> clazz.getMethods().stream())
        .filter(
            method -> method.isPublic() && !method.isStatic() && !method.getName().equals("<init>"))
        .forEach(method -> subSignatures.add(method.getSignature().getSubSignature()));

    List<SootMethod> candidates = new ArrayList<>();
    for (MethodSubSignature subSignature : subSignatures) {
      methodLookup
          .find(receiverType, subSignature)
          .flatMap(resolved -> methodLookup.select(receiverType, resolved))
          .filter(target -> !target.isNative())
          .filter(target -> sizes.isEmpty() || sizes.get().contains(target.getParameterCount()))
          .filter(
              target ->
                  target.getParameterTypes().stream()
                      .allMatch(parameterType -> isCompatible(parameterType, argumentTypes)))
          .ifPresent(candidates::add);
    }
    return candidates;
  }

  /**
   * Whether an argument of one of the given types can be passed to a parameter of the given type.
   * Reflection unboxes primitive values and widens them. If no types are known, any argument is
   * possible.
   */
  private boolean isCompatible(Type parameterType, Set<Type> argumentTypes) {
    if (argumentTypes.isEmpty() || argumentTypes.contains(NullType.getInstance())) {
      return true;
    }
    if (parameterType instanceof ReferenceType) {
      return argumentTypes.stream()
          .anyMatch(
              argumentType ->
                  argumentType.equals(parameterType)
                      || typeHierarchy.isSubtype(parameterType, argumentType));
    }
    if (parameterType instanceof PrimitiveType primitiveType) {
      // the argument is unboxed, then widened
      return argumentTypes.stream()
          .filter(ClassType.class::isInstance)
          .flatMap(
              argumentType -> identifierFactory.getUnboxedType((ClassType) argumentType).stream())
          .anyMatch(
              unboxed -> unboxed.equals(primitiveType) || unboxed.isWideningTo(primitiveType));
    }
    return false;
  }

  /**
   * Binds a {@code Method.invoke} call to a target: the receiver flows to {@code this}, the
   * elements of the argument array flow to the parameters and the return value to the result.
   */
  private boolean bindReflectiveCall(Site site, Node receiver, Value arguments, SootMethod target) {
    if (!target.hasBody()) {
      return false;
    }
    boolean changed = bindReceiver(receiver, target);
    changed |= bindArguments(site, arguments, target);
    changed |= bindReturnValue(site, target);
    return changed;
  }

  /** The objects of the receiver flow to {@code this} of the target. */
  private boolean bindReceiver(Node receiver, SootMethod target) {
    return thisNode(target).map(thisNode -> pta.addEdge(receiver, thisNode)).orElse(false);
  }

  /**
   * The arguments flow to the parameters of the target. When the calling method fills the argument
   * array itself, the value stored at index {@code i} flows to parameter {@code i} only. Otherwise,
   * each element flows to every parameter, as all elements of an array are one node.
   */
  private boolean bindArguments(Site site, Value arguments, SootMethod target) {
    if (!(arguments instanceof Local argumentsLocal)) {
      return false;
    }
    List<Local> parameters = List.copyOf(target.getBody().getParameterLocals());
    Optional<Map<Integer, List<Value>>> stored = storedArguments(site, argumentsLocal);
    if (stored.isPresent()) {
      boolean changed = false;
      for (Map.Entry<Integer, List<Value>> entry : stored.get().entrySet()) {
        if (entry.getKey() < parameters.size()) {
          Local parameter = parameters.get(entry.getKey());
          for (Value value : entry.getValue()) {
            changed |= bind(value, site.method(), parameter, target.getSignature());
          }
        }
      }
      return changed;
    }
    // the index does not matter: it is the node of all elements
    Value elements = new JArrayRef(argumentsLocal, IntConstant.getInstance(0));
    boolean changed = false;
    for (Local parameter : parameters) {
      changed |= bind(elements, site.method(), parameter, target.getSignature());
    }
    return changed;
  }

  /**
   * The values that the calling method stores into the argument array, by index; none if the array
   * may hold other values: if it is not created at the call's method, is stored into at an index
   * that is not a constant, or is used other than for these stores and the call, e.g. passed to
   * another method. javac fills the array of a varargs call this way.
   */
  private Optional<Map<Integer, List<Value>>> storedArguments(Site site, Local arguments) {
    for (Stmt def : arguments.getDefsForLocalUse(site.body().getControlFlowGraph(), site.stmt())) {
      if (!(((AbstractDefinitionStmt) def).getRightOp() instanceof JNewArrayExpr)) {
        return Optional.empty();
      }
    }
    Map<Integer, List<Value>> stored = new HashMap<>();
    for (Stmt stmt : site.body().getStmts()) {
      if (stmt == site.stmt()) {
        continue;
      }
      if (stmt instanceof JAssignStmt assign
          && assign.getLeftOp() instanceof JArrayRef arrayRef
          && arrayRef.getBase().equals(arguments)) {
        if (!(arrayRef.getIndex() instanceof IntConstant index)
            || assign.getRightOp().equals(arguments)) {
          return Optional.empty();
        }
        stored.computeIfAbsent(index.getValue(), i -> new ArrayList<>()).add(assign.getRightOp());
      } else if (stmt.getUses().contains(arguments)) {
        return Optional.empty();
      }
    }
    return Optional.of(stored);
  }

  /** Adds the edge from the value in the calling method to the parameter of the target */
  private boolean bind(
      Value value, MethodSignature method, Local parameter, MethodSignature target) {
    Optional<Node> source = nodeFactory.createNode(value, method);
    Optional<Node> parameterNode = nodeFactory.createNode(parameter, target);
    return source.isPresent()
        && parameterNode.isPresent()
        && pta.addEdge(source.get(), parameterNode.get());
  }

  /** The values that the target returns flow to the result of the call, if it is assigned. */
  private boolean bindReturnValue(Site site, SootMethod target) {
    Optional<Node> result = lhsNode(site);
    if (result.isEmpty()) {
      return false;
    }
    boolean changed = false;
    for (Immediate value : target.getBody().getReturnValues().toList()) {
      Optional<Node> returned = nodeFactory.createNode(value, target.getSignature());
      if (returned.isPresent()) {
        changed |= pta.addEdge(returned.get(), result.get());
      }
    }
    return changed;
  }

  private Optional<Node> thisNode(SootMethod method) {
    if (!method.hasBody()) {
      return Optional.empty();
    }
    return Optional.ofNullable(method.getBody().getThisLocal())
        .flatMap(thisLocal -> nodeFactory.createNode(thisLocal, method.getSignature()));
  }

  private Optional<Node> lhsNode(Site site) {
    if (site.stmt() instanceof JAssignStmt assign) {
      return nodeFactory.createNode(assign.getLeftOp(), site.method());
    }
    return Optional.empty();
  }

  private Optional<Node> receiverNode(Site site) {
    if (site.stmt().getInvokeExpr().get() instanceof AbstractInstanceInvokeExpr instanceInvoke) {
      return nodeFactory.createNode(instanceInvoke.getBase(), site.method());
    }
    return Optional.empty();
  }

  private boolean addCall(Site site, MethodSignature target) {
    if (!calls.computeIfAbsent(site.stmt(), stmt -> new HashSet<>()).add(target)) {
      return false;
    }
    return callGraph.addCall(new CallGraph.Call(site.method(), target, site.stmt()));
  }
}
