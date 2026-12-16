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
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Function;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import sootup.core.IdentifierFactory;
import sootup.core.jimple.Jimple;
import sootup.core.jimple.common.Local;
import sootup.core.jimple.common.Value;
import sootup.core.jimple.common.constant.ClassConstant;
import sootup.core.jimple.common.constant.IntConstant;
import sootup.core.jimple.common.constant.StringConstant;
import sootup.core.jimple.common.expr.AbstractInstanceInvokeExpr;
import sootup.core.jimple.common.expr.AbstractInvokeExpr;
import sootup.core.jimple.common.expr.JCastExpr;
import sootup.core.jimple.common.ref.JFieldRef;
import sootup.core.jimple.common.stmt.JAssignStmt;
import sootup.core.jimple.common.stmt.Stmt;
import sootup.core.model.Body;
import sootup.core.model.MemberResolution;
import sootup.core.model.SootClass;
import sootup.core.model.SootField;
import sootup.core.model.SootMethod;
import sootup.core.signatures.FieldSignature;
import sootup.core.signatures.MethodSignature;
import sootup.core.types.ArrayType;
import sootup.core.types.ClassType;
import sootup.core.types.ReferenceType;
import sootup.core.types.Type;
import sootup.core.views.View;
import sootup.spark.node.Node;
import sootup.spark.node.VariableNode;

/**
 * Models the flow of objects through JDK methods that have no body to analyze (see {@link
 * SparkOptions#isSimulateNatives()}). The JDK's own collections depend on them: for example, {@code
 * ConcurrentHashMap} stores its entries with {@code Unsafe}.
 *
 * <ul>
 *   <li><b>Indirect field and array accesses:</b> {@code Unsafe}, {@code VarHandle} and {@code
 *       AtomicReferenceFieldUpdater}. They are treated like {@code x.f = y} and {@code y = x.f}.
 *       The field {@code f} is found if its offset, handle or updater is in a field that the static
 *       initializer of its class assigns, as is usual. Otherwise, and if {@code x} is not an array,
 *       the access is ignored.
 *   <li>{@code System.arraycopy}: the elements of one array flow to the other.
 *   <li>{@code Object.clone}, also on arrays: as in Soot, the copy is the same abstract object.
 *   <li>{@code Thread.currentThread}: any thread that was started, or the main thread.
 * </ul>
 */
class NativeMethods {

  private static final Set<String> UNSAFE = Set.of("jdk.internal.misc.Unsafe", "sun.misc.Unsafe");
  private static final String VAR_HANDLE = "java.lang.invoke.VarHandle";
  private static final String FIELD_UPDATER =
      "java.util.concurrent.atomic.AtomicReferenceFieldUpdater";

  /** Limits the search for the definition of a value. */
  private static final int MAX_DEFINITIONS = 10;

  /**
   * What an offset, handle or updater gives access to.
   *
   * @param field the field, or null for the elements of an array
   */
  private record Accessed(@Nullable FieldSignature field, boolean isStatic) {
    static final Accessed ARRAY_ELEMENTS = new Accessed(null, false);
  }

  private final View view;
  private final IdentifierFactory identifierFactory;
  private final NodeFactory nodeFactory;
  private final Function<SootMethod, Body> bodies;
  private final ArrayType objectArray;
  private final VariableNode threads;

  /** By the field that holds the offset, handle or updater. */
  private final Map<FieldSignature, Optional<Accessed>> accessors = new ConcurrentHashMap<>();

  NativeMethods(
      @NonNull View view,
      @NonNull NodeFactory nodeFactory,
      @NonNull Function<SootMethod, Body> bodies) {
    this.view = view;
    this.identifierFactory = view.getIdentifierFactory();
    this.nodeFactory = nodeFactory;
    this.bodies = bodies;
    this.objectArray =
        identifierFactory.getArrayType(identifierFactory.getClassType("java.lang.Object"), 1);
    this.threads = nodeFactory.globalVariable("<threads>", threadType());
  }

  private ClassType threadType() {
    return identifierFactory.getClassType("java.lang.Thread");
  }

  /**
   * Adds the edges for the given call, if it is one of the modeled methods.
   *
   * @param lhs the variable the result is assigned to, if any
   */
  void addFlows(
      @NonNull MethodSignature caller,
      @NonNull AbstractInvokeExpr call,
      @NonNull Optional<Value> lhs,
      @NonNull BiConsumer<Node, Node> addEdge) {
    Flows flows = new Flows(caller, addEdge);
    MethodSignature callee = call.getMethodSignature();
    String name = callee.getName();
    String declaringClass = callee.getDeclClassType().getFullyQualifiedName();
    if (UNSAFE.contains(declaringClass)) {
      addUnsafeAccess(flows, call, lhs);
    } else if (declaringClass.equals(VAR_HANDLE) || declaringClass.equals(FIELD_UPDATER)) {
      if (call instanceof AbstractInstanceInvokeExpr access) {
        addHandleAccess(flows, access, lhs);
      }
    } else if (name.equals("arraycopy") && declaringClass.equals("java.lang.System")) {
      flows.assignElements(call.getArg(0), call.getArg(2));
    } else if (name.equals("clone") && call.getArgCount() == 0) {
      if (lhs.isPresent() && isObjectClone(call)) {
        flows.assign(((AbstractInstanceInvokeExpr) call).getBase(), lhs.get());
      }
    } else if (declaringClass.equals("java.lang.Thread")) {
      switch (name) {
        case "currentThread", "currentCarrierThread" -> {
          addEdge.accept(
              nodeFactory.allocation(threadType(), threads.getContainingMethodSig(), "<main>"),
              threads);
          lhs.flatMap(l -> nodeFactory.createNode(l, caller))
              .ifPresent(node -> addEdge.accept(threads, node));
        }
        case "start0" ->
            nodeFactory
                .createNode(((AbstractInstanceInvokeExpr) call).getBase(), caller)
                .ifPresent(node -> addEdge.accept(node, threads));
        case "setCurrentThread" ->
            nodeFactory
                .createNode(call.getArg(0), caller)
                .ifPresent(node -> addEdge.accept(node, threads));
        default -> {}
      }
    }
  }

  /** Whether the call runs the native method {@code Object.clone}, or copies an array. */
  private boolean isObjectClone(AbstractInvokeExpr call) {
    if (!(call instanceof AbstractInstanceInvokeExpr instanceCall)) {
      return false;
    }
    if (instanceCall.getBase().getType() instanceof ArrayType) {
      return true;
    }
    // if the class is known and overrides clone(), the method is found
    return MemberResolution.resolveMethod(view, call.getMethodSignature())
        .map(m -> m.getDeclaringClassType().getFullyQualifiedName().equals("java.lang.Object"))
        .orElse(true);
  }

  /** E.g. {@code compareAndSetReference(Object o, long offset, Object expected, Object x)}. */
  private void addUnsafeAccess(Flows flows, AbstractInvokeExpr call, Optional<Value> lhs) {
    List<Type> parameters = call.getMethodSignature().getParameterTypes();
    if (parameters.size() < 2
        || !(parameters.get(0) instanceof ReferenceType)
        || !parameters.get(1).toString().equals("long")) {
      return;
    }
    boolean reads = call.getType() instanceof ReferenceType;
    boolean writes =
        parameters.size() > 2 && parameters.get(parameters.size() - 1) instanceof ReferenceType;
    if (!reads && !writes) {
      return; // a primitive value
    }
    Value object = call.getArg(0);
    Optional<Accessed> accessed =
        object.getType() instanceof ArrayType
            ? Optional.of(Accessed.ARRAY_ELEMENTS)
            : accessed(flows.caller, call.getArg(1));
    accessed.ifPresent(
        a ->
            flows.access(
                a,
                object,
                writes ? call.getArg(call.getArgCount() - 1) : null,
                reads ? lhs.orElse(null) : null));
  }

  /** E.g. {@code handle.compareAndSet(o, expected, x)}, for a {@code VarHandle} or an updater. */
  private void addHandleAccess(Flows flows, AbstractInstanceInvokeExpr call, Optional<Value> lhs) {
    String name = call.getMethodSignature().getName();
    boolean reads = name.startsWith("get") || name.startsWith("compareAndExchange");
    boolean writes =
        name.startsWith("set")
            || name.startsWith("lazySet")
            || name.startsWith("compareAnd")
            || name.startsWith("weakCompareAnd")
            || name.startsWith("getAndSet");
    if (!reads && !writes) {
      return;
    }
    Value object = call.getArgCount() > 0 ? call.getArg(0) : null;
    accessed(flows.caller, call.getBase())
        .or(
            () ->
                object != null && object.getType() instanceof ArrayType
                    ? Optional.of(Accessed.ARRAY_ELEMENTS)
                    : Optional.empty())
        .ifPresent(
            a ->
                flows.access(
                    a,
                    object,
                    writes && call.getArgCount() > 0 ? call.getArg(call.getArgCount() - 1) : null,
                    reads ? lhs.orElse(null) : null));
  }

  /** What the offset, handle or updater {@code accessor} gives access to, if it can be found. */
  private Optional<Accessed> accessed(MethodSignature method, Value accessor) {
    return view.getMethod(method)
        .filter(SootMethod::hasBody)
        .flatMap(m -> accessed(bodies.apply(m), accessor));
  }

  private Optional<Accessed> accessed(Body body, Value accessor) {
    Value definition = definition(body, accessor);
    if (definition instanceof JFieldRef fieldRef) {
      FieldSignature holder =
          MemberResolution.resolveField(view, fieldRef.getFieldSignature())
              .<FieldSignature>map(SootField::getSignature)
              .orElse(fieldRef.getFieldSignature());
      Optional<Accessed> known = accessors.get(holder);
      if (known == null) {
        accessors.put(holder, Optional.empty()); // in case a field depends on itself
        known = initialValue(holder);
        accessors.put(holder, known);
      }
      return known;
    }
    if (!(definition instanceof AbstractInvokeExpr creation)) {
      return Optional.empty();
    }
    List<? extends Value> args = creation.getArgs();
    return switch (creation.getMethodSignature().getName()) {
      case "arrayElementVarHandle" -> Optional.of(Accessed.ARRAY_ELEMENTS);
      // MethodHandles.Lookup.find..VarHandle(class, name, type)
      case "findVarHandle", "findStaticVarHandle" ->
          args.size() == 3 ? field(body, args.get(0), args.get(1)) : Optional.empty();
      // AtomicReferenceFieldUpdater.newUpdater(class, type, name)
      case "newUpdater" ->
          args.size() == 3 ? field(body, args.get(0), args.get(2)) : Optional.empty();
      case "objectFieldOffset", "staticFieldOffset" -> {
        if (args.size() == 2) { // (class, name)
          yield field(body, args.get(0), args.get(1));
        }
        // (class.getDeclaredField(name))
        yield args.size() == 1
                && definition(body, args.get(0)) instanceof AbstractInstanceInvokeExpr getField
                && getField.getMethodSignature().getName().equals("getDeclaredField")
            ? field(body, getField.getBase(), getField.getArg(0))
            : Optional.empty();
      }
      default -> Optional.empty();
    };
  }

  /** What the value that the static initializer assigns to {@code holder} gives access to. */
  private Optional<Accessed> initialValue(FieldSignature holder) {
    return view.getClass(holder.getDeclClassType())
        .flatMap(c -> c.getMethod(identifierFactory.parseMethodSubSignature("void <clinit>()")))
        .filter(SootMethod::hasBody)
        .map(bodies)
        .flatMap(
            body ->
                body.getStmts().stream()
                    .filter(
                        s ->
                            s instanceof JAssignStmt assign
                                && assign.getLeftOp() instanceof JFieldRef ref
                                && ref.getFieldSignature().equals(holder))
                    .map(s -> accessed(body, ((JAssignStmt) s).getRightOp()))
                    .flatMap(Optional::stream)
                    .findFirst());
  }

  private Optional<Accessed> field(Body body, Value declaringClass, Value name) {
    if (!(definition(body, declaringClass) instanceof ClassConstant constant)
        || !constant.isRefType()
        || !(definition(body, name) instanceof StringConstant fieldName)) {
      return Optional.empty();
    }
    String descriptor = constant.getValue();
    ClassType classType =
        identifierFactory.getClassType(
            descriptor.substring(1, descriptor.length() - 1).replace('/', '.'));
    return view.getClass(classType).map(SootClass::getFields).stream()
        .flatMap(Set::stream)
        .filter(f -> f.getName().equals(fieldName.getValue()))
        .map(f -> new Accessed(f.getSignature(), f.isStatic()))
        .findFirst();
  }

  /** Follows assignments and casts of locals that are assigned only once. */
  private static Value definition(Body body, Value value) {
    for (int i = 0; i < MAX_DEFINITIONS; i++) {
      if (value instanceof JCastExpr cast) {
        value = cast.getOp();
      }
      if (!(value instanceof Local local)) {
        return value;
      }
      List<Value> assigned = new ArrayList<>();
      for (Stmt s : body.getStmts()) {
        if (s instanceof JAssignStmt assign && assign.getLeftOp().equals(local)) {
          assigned.add(assign.getRightOp());
        }
      }
      if (assigned.size() != 1) {
        return value;
      }
      value = assigned.get(0);
    }
    return value;
  }

  /** Adds edges between values of one method. */
  private final class Flows {
    private final MethodSignature caller;
    private final BiConsumer<Node, Node> addEdge;

    Flows(MethodSignature caller, BiConsumer<Node, Node> addEdge) {
      this.caller = caller;
      this.addEdge = addEdge;
    }

    void assign(Value from, Value to) {
      if (!(from.getType() instanceof ReferenceType) || !(to.getType() instanceof ReferenceType)) {
        return;
      }
      Optional<Node> source = nodeFactory.createNode(from, caller);
      Optional<Node> target = nodeFactory.createNode(to, caller);
      if (source.isPresent() && target.isPresent()) {
        addEdge.accept(source.get(), target.get());
      }
    }

    /** {@code object.field = written; read = object.field}, with null for none. */
    void access(
        Accessed accessed, @Nullable Value object, @Nullable Value written, @Nullable Value read) {
      Value place;
      if (accessed.isStatic()) {
        place = Jimple.newStaticFieldRef(accessed.field());
      } else if (!(object instanceof Local base)) {
        return;
      } else if (accessed.field() == null) {
        place = Jimple.newArrayRef(asArray(base), IntConstant.getInstance(0));
      } else {
        place = Jimple.newInstanceFieldRef(base, accessed.field());
      }
      if (written != null) {
        assign(written, place);
      }
      if (read != null) {
        assign(place, read);
      }
    }

    /** {@code to[*] = from[*]} */
    void assignElements(Value from, Value to) {
      if (from instanceof Local source && to instanceof Local target) {
        Local element =
            Jimple.newLocal(
                "<element of " + source.getName() + " for " + target.getName() + ">",
                identifierFactory.getClassType("java.lang.Object"));
        assign(Jimple.newArrayRef(asArray(source), IntConstant.getInstance(0)), element);
        assign(element, Jimple.newArrayRef(asArray(target), IntConstant.getInstance(0)));
      }
    }

    /** A local of array type with the objects of {@code local}, which may be declared Object. */
    private Local asArray(Local local) {
      if (local.getType() instanceof ArrayType) {
        return local;
      }
      Local array = Jimple.newLocal("<" + local.getName() + " as array>", objectArray);
      assign(local, array);
      return array;
    }
  }
}
