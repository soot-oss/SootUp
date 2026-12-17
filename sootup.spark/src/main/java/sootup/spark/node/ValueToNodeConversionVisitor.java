package sootup.spark.node;

/*-
 * #%L
 * SootUp
 * %%
 * Copyright (C) 2002-2025 Ondrej Lhotak, Kadiray Karakaya and others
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
import java.util.Optional;
import lombok.AccessLevel;
import lombok.NonNull;
import lombok.experimental.FieldDefaults;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.jspecify.annotations.Nullable;
import sootup.core.IdentifierFactory;
import sootup.core.jimple.common.Local;
import sootup.core.jimple.common.Value;
import sootup.core.jimple.common.constant.BooleanConstant;
import sootup.core.jimple.common.constant.ClassConstant;
import sootup.core.jimple.common.constant.DoubleConstant;
import sootup.core.jimple.common.constant.EnumConstant;
import sootup.core.jimple.common.constant.FloatConstant;
import sootup.core.jimple.common.constant.IntConstant;
import sootup.core.jimple.common.constant.LongConstant;
import sootup.core.jimple.common.constant.MethodHandle;
import sootup.core.jimple.common.constant.MethodType;
import sootup.core.jimple.common.constant.NullConstant;
import sootup.core.jimple.common.constant.StringConstant;
import sootup.core.jimple.common.expr.JAddExpr;
import sootup.core.jimple.common.expr.JAndExpr;
import sootup.core.jimple.common.expr.JCastExpr;
import sootup.core.jimple.common.expr.JCmpExpr;
import sootup.core.jimple.common.expr.JCmpgExpr;
import sootup.core.jimple.common.expr.JCmplExpr;
import sootup.core.jimple.common.expr.JDivExpr;
import sootup.core.jimple.common.expr.JEqExpr;
import sootup.core.jimple.common.expr.JGeExpr;
import sootup.core.jimple.common.expr.JGtExpr;
import sootup.core.jimple.common.expr.JInstanceOfExpr;
import sootup.core.jimple.common.expr.JLeExpr;
import sootup.core.jimple.common.expr.JLengthExpr;
import sootup.core.jimple.common.expr.JLtExpr;
import sootup.core.jimple.common.expr.JMulExpr;
import sootup.core.jimple.common.expr.JNeExpr;
import sootup.core.jimple.common.expr.JNegExpr;
import sootup.core.jimple.common.expr.JNewArrayExpr;
import sootup.core.jimple.common.expr.JNewExpr;
import sootup.core.jimple.common.expr.JNewMultiArrayExpr;
import sootup.core.jimple.common.expr.JOrExpr;
import sootup.core.jimple.common.expr.JPhiExpr;
import sootup.core.jimple.common.expr.JRemExpr;
import sootup.core.jimple.common.expr.JShlExpr;
import sootup.core.jimple.common.expr.JShrExpr;
import sootup.core.jimple.common.expr.JSubExpr;
import sootup.core.jimple.common.expr.JUshrExpr;
import sootup.core.jimple.common.expr.JXorExpr;
import sootup.core.jimple.common.ref.*;
import sootup.core.jimple.visitor.AbstractValueVisitor;
import sootup.core.model.MemberResolution;
import sootup.core.model.SootField;
import sootup.core.signatures.FieldSignature;
import sootup.core.signatures.MethodSignature;
import sootup.core.types.ArrayType;
import sootup.core.types.ClassType;
import sootup.core.types.ReferenceType;
import sootup.core.types.Type;
import sootup.core.types.VoidType;
import sootup.core.views.View;
import sootup.spark.Engine;
import sootup.spark.SparkOptions;

/**
 * {@link Value} to {@link Node} converter. Supported nodes according to the Spark thesis:
 *
 * <ul>
 *   <li>AllocationNode
 *   <li>VariableNode
 *   <li>FieldRefNode
 * </ul>
 */
@Slf4j
@FieldDefaults(level = AccessLevel.PRIVATE)
public class ValueToNodeConversionVisitor extends AbstractValueVisitor {

  final MethodSignature containingMethodSig;
  final SparkOptions sparkOptions;
  final IdentifierFactory identifierFactory;
  final MethodSignature globalScope;
  final FieldSignature arrayElementField;

  /**
   * Name of the pseudo field that represents all elements of an array; no Java field can have it
   */
  public static final String ARRAY_ELEMENT_FIELD_NAME = "<arrayElement>";

  final @Nullable View view;
  Node node;

  public ValueToNodeConversionVisitor(
      MethodSignature containingMethodSig,
      SparkOptions sparkOptions,
      @NonNull IdentifierFactory identifierFactory) {
    this(containingMethodSig, sparkOptions, identifierFactory, null);
  }

  /**
   * @param view if not null, field references are resolved to the declared fields in this view
   */
  public ValueToNodeConversionVisitor(
      MethodSignature containingMethodSig,
      SparkOptions sparkOptions,
      @NonNull IdentifierFactory identifierFactory,
      @Nullable View view) {
    this.containingMethodSig = containingMethodSig;
    this.sparkOptions = sparkOptions;
    this.identifierFactory = identifierFactory;
    this.view = view;
    this.globalScope = globalScope(identifierFactory);
    this.arrayElementField = arrayElementField(identifierFactory);
  }

  /** The pseudo field that represents all elements of an array. */
  public static FieldSignature arrayElementField(@NonNull IdentifierFactory identifierFactory) {
    return identifierFactory.getFieldSignature(
        ARRAY_ELEMENT_FIELD_NAME,
        SyntheticClassType.GLOBAL,
        identifierFactory.getClassType("java.lang.Object"));
  }

  /**
   * Resolves a field reference to the declared field, so that all references to a field share one
   * field node regardless of the class through which the field is accessed. References that cannot
   * be resolved, or are converted without a view, are kept as they are.
   */
  private FieldSignature resolve(FieldSignature reference) {
    if (view == null) {
      return reference;
    }
    return MemberResolution.resolveField(view, reference)
        .<FieldSignature>map(SootField::getSignature)
        .orElse(reference);
  }

  /**
   * returns a node as a result of the value to node conversion
   *
   * @return an optional PAG node
   */
  public Optional<Node> getResult() {
    return Optional.ofNullable(node);
  }

  @Override
  public void caseCastExpr(@NonNull JCastExpr expr) {
    // x = (T) y: pointer flows from y unchanged (no type filtering)
    expr.getOp().accept(this);
  }

  @Override
  public void caseNewArrayExpr(@NonNull JNewArrayExpr expr) {
    // an array is an object: references stored in its elements flow through it
    allocate(expr.getType());
  }

  @Override
  public void caseBooleanConstant(@NonNull BooleanConstant constant) {
    ignore(constant);
  }

  @Override
  public void caseClassConstant(@NonNull ClassConstant constant) {
    // an object like any other: methods are called on it, e.g. A.class.cast(o), and reflective
    // calls are resolved with it
    String descriptor = constant.getValue();
    if (constant.isRefType()) {
      // the value is a descriptor such as "Lpkg/Foo;": strip "L" and ";", and use dots
      String className = descriptor.substring(1, descriptor.length() - 1).replace('/', '.');
      this.node = classObject(identifierFactory, identifierFactory.getClassType(className));
    } else {
      // an array class: identified by its descriptor, as no reflective call instantiates it
      this.node = classObjectWithSite(identifierFactory, descriptor);
    }
  }

  /**
   * The object of type {@code java.lang.Class} that represents the given class. There is one such
   * object per class, shared by all methods. Its site is the represented class, which {@code
   * typesForSites} must not drop.
   */
  public static AllocationNode classObject(
      @NonNull IdentifierFactory identifierFactory, @NonNull ClassType representedClass) {
    return classObjectWithSite(identifierFactory, representedClass);
  }

  private static AllocationNode classObjectWithSite(
      IdentifierFactory identifierFactory, Object representedClass) {
    return AllocationNode.builder()
        .type(identifierFactory.getClassType("java.lang.Class"))
        .containingMethodSig(globalScope(identifierFactory))
        .allocationSite(representedClass)
        .build();
  }

  /** The class that the given object of type {@code java.lang.Class} represents, if known. */
  public static Optional<ClassType> representedClass(@NonNull AllocationNode node) {
    if (node.getAllocationSite() instanceof ClassType representedClass
        && node.getType() instanceof ClassType type
        && type.getFullyQualifiedName().equals("java.lang.Class")) {
      return Optional.of(representedClass);
    }
    return Optional.empty();
  }

  @Override
  public void caseDoubleConstant(@NonNull DoubleConstant constant) {
    ignore(constant);
  }

  @Override
  public void caseEnumConstant(@NonNull EnumConstant constant) {
    ignore(constant);
  }

  @Override
  public void caseFloatConstant(@NonNull FloatConstant constant) {
    ignore(constant);
  }

  @Override
  public void caseIntConstant(@NonNull IntConstant constant) {
    ignore(constant);
  }

  @Override
  public void caseLongConstant(@NonNull LongConstant constant) {
    ignore(constant);
  }

  @Override
  public void caseMethodHandle(@NonNull MethodHandle v) {
    ignore(v);
  }

  @Override
  public void caseMethodType(@NonNull MethodType v) {
    ignore(v);
  }

  @Override
  public void caseNullConstant(@NonNull NullConstant constant) {
    ignore(constant);
  }

  @Override
  public void caseAddExpr(@NonNull JAddExpr expr) {
    ignore(expr);
  }

  @Override
  public void caseAndExpr(@NonNull JAndExpr expr) {
    ignore(expr);
  }

  @Override
  public void caseCmpExpr(@NonNull JCmpExpr expr) {
    ignore(expr);
  }

  @Override
  public void caseCmpgExpr(@NonNull JCmpgExpr expr) {
    ignore(expr);
  }

  @Override
  public void caseCmplExpr(@NonNull JCmplExpr expr) {
    ignore(expr);
  }

  @Override
  public void caseDivExpr(@NonNull JDivExpr expr) {
    ignore(expr);
  }

  @Override
  public void caseEqExpr(@NonNull JEqExpr expr) {
    ignore(expr);
  }

  @Override
  public void caseGeExpr(@NonNull JGeExpr expr) {
    ignore(expr);
  }

  @Override
  public void caseGtExpr(@NonNull JGtExpr expr) {
    ignore(expr);
  }

  @Override
  public void caseInstanceOfExpr(@NonNull JInstanceOfExpr expr) {
    ignore(expr);
  }

  @Override
  public void caseLeExpr(@NonNull JLeExpr expr) {
    ignore(expr);
  }

  @Override
  public void caseLengthExpr(@NonNull JLengthExpr expr) {
    ignore(expr);
  }

  @Override
  public void caseLtExpr(@NonNull JLtExpr expr) {
    ignore(expr);
  }

  @Override
  public void caseMulExpr(@NonNull JMulExpr expr) {
    ignore(expr);
  }

  @Override
  public void caseNeExpr(@NonNull JNeExpr expr) {
    ignore(expr);
  }

  @Override
  public void caseNegExpr(@NonNull JNegExpr expr) {
    ignore(expr);
  }

  @Override
  public void caseOrExpr(@NonNull JOrExpr expr) {
    ignore(expr);
  }

  @Override
  public void caseRemExpr(@NonNull JRemExpr expr) {
    ignore(expr);
  }

  @Override
  public void caseShlExpr(@NonNull JShlExpr expr) {
    ignore(expr);
  }

  @Override
  public void caseShrExpr(@NonNull JShrExpr expr) {
    ignore(expr);
  }

  @Override
  public void caseSubExpr(@NonNull JSubExpr expr) {
    ignore(expr);
  }

  @Override
  public void caseUshrExpr(@NonNull JUshrExpr expr) {
    ignore(expr);
  }

  @Override
  public void caseXorExpr(@NonNull JXorExpr expr) {
    ignore(expr);
  }

  @Override
  public void casePhiExpr(JPhiExpr expr) {
    ignore(expr);
  }

  @Override
  public void caseCaughtExceptionRef(@NonNull JCaughtExceptionRef ref) {
    // a handler may catch any thrown exception
    this.node = thrownExceptions(identifierFactory);
  }

  /**
   * The global variable that holds all thrown exceptions: {@code throw} statements assign to it,
   * and {@code @caughtexception} reads from it, like in Soot's Spark.
   */
  public static VariableNode thrownExceptions(@NonNull IdentifierFactory identifierFactory) {
    return VariableNode.builder()
        .name("<thrown exceptions>")
        .type(identifierFactory.getClassType("java.lang.Throwable"))
        .containingMethodSig(globalScope(identifierFactory))
        .build();
  }

  @Override
  public void caseNewMultiArrayExpr(@NonNull JNewMultiArrayExpr expr) {
    // the outermost array; NodeFactory#createInnerArrayEdges models the arrays it contains
    allocate(expr.getType());
  }

  @Override
  public void caseNewExpr(@NonNull JNewExpr expr) {
    allocate(expr.getType());
  }

  private void allocate(@NonNull Type type) {
    this.node = allocation(type);
  }

  /** Returns a new allocation node of the given type in the containing method. */
  @NonNull
  public AllocationNode allocation(@NonNull Type type) {
    return allocation(sparkOptions, type, containingMethodSig, Engine.incrementAndGetAllocCount());
  }

  /**
   * The object of the given type created at the given site. With {@code typesForSites}, all objects
   * of a type are one object: the site is dropped, and allocation nodes without a site are equal if
   * their types are. Objects whose site is their identity, such as lambdas, are not created here.
   */
  @NonNull
  public static AllocationNode allocation(
      @NonNull SparkOptions sparkOptions,
      @NonNull Type type,
      @NonNull MethodSignature containingMethodSig,
      @NonNull Object site) {
    return AllocationNode.builder()
        .type(type)
        .containingMethodSig(containingMethodSig)
        .allocationSite(sparkOptions.isTypesForSites() ? null : site)
        .build();
  }

  @Override
  public void caseStaticFieldRef(@NonNull JStaticFieldRef ref) {
    this.node = globalField(resolve(ref.getFieldSignature()), globalScope);
  }

  /** The pseudo method that global nodes, e.g. those of static fields, belong to. */
  @NonNull
  public static MethodSignature globalScope(@NonNull IdentifierFactory identifierFactory) {
    return identifierFactory.getMethodSignature(
        SyntheticClassType.GLOBAL, "GLOBAL_SCOPE", VoidType.getInstance(), Collections.emptyList());
  }

  /**
   * The node of a field that is one global variable, shared by all methods: a static field, or any
   * field in field-based mode ({@code SparkOptions#isIgnoreBaseObjects()}). Writes and reads of it
   * are assignments.
   *
   * @param globalScope see {@link #globalScope(IdentifierFactory)}
   */
  @NonNull
  public static StaticFieldRefNode globalField(
      @NonNull FieldSignature field, @NonNull MethodSignature globalScope) {
    return StaticFieldRefNode.builder()
        .field(field)
        .type(field.getType())
        .containingMethodSig(globalScope)
        .build();
  }

  @Override
  public void caseInstanceFieldRef(@NonNull JInstanceFieldRef ref) {
    FieldSignature field = resolve(ref.getFieldSignature());
    if (sparkOptions.isIgnoreBaseObjects()) {
      // field-based: the field is one global variable, whatever object it belongs to
      this.node = globalField(field, globalScope);
      return;
    }
    val base =
        VariableNode.builder()
            .name(ref.getBase().getName())
            .type(ref.getBase().getType())
            .containingMethodSig(containingMethodSig)
            .build();
    this.node =
        InstanceFieldRefNode.builder()
            .base(base)
            .field(field)
            .type(ref.getType())
            .containingMethodSig(containingMethodSig)
            .build();
  }

  @Override
  public void caseArrayRef(@NonNull JArrayRef ref) {
    val type = ref.getBase().getType();
    if (type instanceof ArrayType) {
      // Only arrays of references can hold objects. All elements of an array are modeled as one
      // field, independent of the index and of the static type of the array, so that a[0] and a[i]
      // as well as an Object[] and a String[] view of the same array refer to the same elements.
      if (ref.getType() instanceof ReferenceType) {
        this.node = arrayElements(ref.getBase().getName(), type, ref.getType());
      }
    }
  }

  /**
   * Returns the node for the elements of the arrays that the variable with the given name and type
   * in the containing method points to.
   *
   * @param baseName the name of the variable
   * @param baseType the type of the variable, so that the base is the node of that variable
   * @param elementType the type of the elements
   */
  @NonNull
  public InstanceFieldRefNode arrayElements(
      @NonNull String baseName, @NonNull Type baseType, @NonNull Type elementType) {
    // also in field-based mode the elements belong to the array objects, as in Soot
    val base =
        VariableNode.builder()
            .name(baseName)
            .type(baseType)
            .containingMethodSig(containingMethodSig)
            .build();
    return InstanceFieldRefNode.builder()
        .base(base)
        .field(arrayElementField)
        .type(elementType)
        .containingMethodSig(containingMethodSig)
        .build();
  }

  @Override
  public void caseParameterRef(@NonNull JParameterRef ref) {
    this.node =
        VariableNode.builder()
            .name("@parameter" + ref.getIndex())
            .type(ref.getType())
            .containingMethodSig(containingMethodSig)
            .build();
  }

  @Override
  public void caseThisRef(@NonNull JThisRef ref) {
    this.node =
        VariableNode.builder()
            .name("@this")
            .type(ref.getType())
            .containingMethodSig(containingMethodSig)
            .build();
  }

  @Override
  public void caseLocal(@NonNull Local local) {
    this.node =
        VariableNode.builder()
            .type(local.getType())
            .name(local.getName())
            .containingMethodSig(containingMethodSig)
            .build();
  }

  @Override
  public void caseStringConstant(@NonNull StringConstant constant) {
    // equal constants are one object in all methods (JLS 3.10.5): its site is the constant itself
    this.node =
        AllocationNode.builder()
            .type(constant.getType())
            .containingMethodSig(globalScope)
            .allocationSite(sparkOptions.isTypesForSites() ? null : constant)
            .build();
  }

  @Override
  public void defaultCaseValue(@NonNull Value v) {
    log.warn("Unimplemented node conversion for value: {} of type: {}", v, v.getClass());
  }

  // For the cases that should safely be ignored for PTA
  public void ignore(@NonNull Value v) {}
}
