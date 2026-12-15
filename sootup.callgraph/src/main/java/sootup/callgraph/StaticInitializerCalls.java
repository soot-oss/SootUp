package sootup.callgraph;

/*-
 * #%L
 * Soot - a J*va Optimization Framework
 * %%
 * Copyright (C) 2019-2020 Linghui Luo, Christian Brüggemann, Ben Hermann, Markus Schmidt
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

import com.google.common.collect.ArrayListMultimap;
import com.google.common.collect.HashBasedTable;
import com.google.common.collect.Table;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.jspecify.annotations.NonNull;
import sootup.callgraph.CallGraph.Call;
import sootup.callgraph.scope.CallFilter;
import sootup.callgraph.scope.ExplorationVerdict;
import sootup.callgraph.scope.VirtualCallResolver;
import sootup.core.IdentifierFactory;
import sootup.core.graph.BasicBlock;
import sootup.core.graph.ControlFlowGraph;
import sootup.core.jimple.common.Value;
import sootup.core.jimple.common.expr.AbstractInvokeExpr;
import sootup.core.jimple.common.expr.JStaticInvokeExpr;
import sootup.core.jimple.common.ref.JStaticFieldRef;
import sootup.core.jimple.common.stmt.InvokableStmt;
import sootup.core.jimple.common.stmt.JAssignStmt;
import sootup.core.jimple.common.stmt.Stmt;
import sootup.core.model.Body;
import sootup.core.model.SootMethod;
import sootup.core.signatures.MethodSignature;
import sootup.core.signatures.MethodSubSignature;
import sootup.core.typehierarchy.TypeHierarchy;
import sootup.core.types.ClassType;
import sootup.core.views.View;

/**
 * The calls to static initializers ({@code <clinit>}) that the statements of a method trigger:
 * accessing a static field, invoking a static method and instantiating a class trigger the static
 * initializers of the class and its superclasses, as far as the {@link VirtualCallResolver} admits
 * them. Shared by the call graph algorithms and the analyses that build their own call graph.
 */
public final class StaticInitializerCalls {

  @NonNull private final View view;
  @NonNull private final TypeHierarchy typeHierarchy;
  @NonNull private final VirtualCallResolver virtualCallResolver;

  public StaticInitializerCalls(
      @NonNull View view, @NonNull VirtualCallResolver virtualCallResolver) {
    this.view = view;
    this.typeHierarchy = view.getTypeHierarchy();
    this.virtualCallResolver = virtualCallResolver;
  }

  /**
   * The static initializers of the classes that declare the entry points, which the JVM runs before
   * them; the call graph algorithms add them as roots with {@code seedEntryPointClinits}.
   *
   * @param entryPoints the entry points of the call graph
   * @return the static initializers of the entry points' classes that are in the view
   */
  @NonNull
  public List<MethodSignature> ofEntryPoints(@NonNull List<MethodSignature> entryPoints) {
    IdentifierFactory identifierFactory = view.getIdentifierFactory();
    return entryPoints.stream()
        .map(
            entryPoint ->
                identifierFactory.getStaticInitializerSignature(entryPoint.getDeclClassType()))
        .filter(clinit -> view.getMethod(clinit).isPresent())
        .toList();
  }

  /**
   * Resolves all potential static initializer calls caused by the given source method. This method
   * iterates over the sorted blocks of the source method, tracking whether each block contains a
   * static initializer ({@code <clinit>}) call for a specific class type. If all visited
   * predecessor blocks (meaning all statements in those blocks have been fully processed) already
   * contain a static initializer call for a given class type, the current block inherits this
   * state. Consequently, if a static initializer call is guaranteed to have occurred on all
   * incoming control flow paths, subsequent calls to the same initializer in the current block are
   * pruned to avoid creating duplicate edges.
   *
   * @param sourceMethod the inspected source method
   * @param body the body of the source method as the analysis sees it
   * @param callFilter the statements whose calls are resolved
   * @return a multimap containing the resolved potential static initializer calls
   */
  @NonNull
  public ArrayListMultimap<ClassType, Call> of(
      @NonNull SootMethod sourceMethod, @NonNull Body body, @NonNull CallFilter callFilter) {
    IdentifierFactory id = view.getIdentifierFactory();
    MethodSignature sourceMethodSignature = sourceMethod.getSignature();
    MethodSubSignature sourceMethodSubSignature = sourceMethodSignature.getSubSignature();
    ArrayListMultimap<ClassType, Call> potentialClinitCalls = ArrayListMultimap.create();
    InstantiateClassValueVisitor instantiateVisitor = new InstantiateClassValueVisitor();
    // row: classType of potential static initializer call
    // column: block of the invokeStmt
    // value: true, if the classType has a static initializer call in the block
    Table<ClassType, BasicBlock<?>, Boolean> table = HashBasedTable.create();
    Set<BasicBlock<?>> visitedBlocks = new HashSet<>();
    body.getControlFlowGraph()
        .getBlocksSorted()
        .forEach(
            basicBlock -> {
              // propagate the clinit flags from predecessors BEFORE evaluating statements
              List<?> preBlocks = basicBlock.getPredecessors();
              if (!preBlocks.isEmpty()) {
                BasicBlock<?> firstPre = findFirstVisitedPredBlock(preBlocks, visitedBlocks);
                if (firstPre != null) {
                  Set<ClassType> clinitFlagsInFirstPred = new HashSet<>();
                  Map<ClassType, Boolean> firstPreClasses = table.column(firstPre);
                  for (Map.Entry<ClassType, Boolean> entry : firstPreClasses.entrySet()) {
                    if (entry.getValue()) {
                      clinitFlagsInFirstPred.add(entry.getKey());
                    }
                  }
                  for (Object preObj : preBlocks) {
                    BasicBlock<?> preBlock = (BasicBlock<?>) preObj;
                    if (!preBlock.equals(basicBlock) && visitedBlocks.contains(preBlock)) {
                      clinitFlagsInFirstPred.removeIf(
                          classType -> !Boolean.TRUE.equals(table.get(classType, preBlock)));
                    }
                  }
                  // apply inherited state to the current block
                  for (ClassType type : clinitFlagsInFirstPred) {
                    table.put(type, basicBlock, Boolean.TRUE);
                  }
                }
              }
              // iterate over stmts
              for (Stmt stmt : basicBlock.getStmts()) {
                if (!stmt.isInvokableStmt()) {
                  continue;
                }
                InvokableStmt invokableStmt = stmt.asInvokableStmt();
                // static field usage
                ClassType targetClass = null;
                if (invokableStmt.containsFieldRef()
                    && invokableStmt.getFieldRef() instanceof JStaticFieldRef) {
                  targetClass = invokableStmt.getFieldRef().getFieldSignature().getDeclClassType();
                  if (!(targetClass
                          .getFullyQualifiedName()
                          .equals(sourceMethodSignature.getDeclClassType().getFullyQualifiedName())
                      && id.isStaticInitializerSubSignature(sourceMethodSubSignature))) {
                    potentialClinitCalls.putAll(
                        findStaticInitializerCalls(
                            sourceMethod, body, callFilter, targetClass, invokableStmt, table));
                  }
                }
                // static method
                if (invokableStmt.getInvokeExpr().isPresent()) {
                  // static method call
                  AbstractInvokeExpr expr = invokableStmt.getInvokeExpr().get();
                  if (expr instanceof JStaticInvokeExpr) {
                    ClassType newTargetClass = expr.getMethodSignature().getDeclClassType();
                    // checks if the field points to the same clinit
                    if (!newTargetClass.equals(targetClass)) {
                      if (!(newTargetClass
                              .getFullyQualifiedName()
                              .equals(
                                  sourceMethodSignature.getDeclClassType().getFullyQualifiedName())
                          && id.isStaticInitializerSubSignature(sourceMethodSubSignature))) {
                        potentialClinitCalls.putAll(
                            findStaticInitializerCalls(
                                sourceMethod,
                                body,
                                callFilter,
                                newTargetClass,
                                invokableStmt,
                                table));
                      }
                    }
                  }
                } else {
                  if (invokableStmt instanceof JAssignStmt) {
                    Value rightOp = ((JAssignStmt) invokableStmt).getRightOp();
                    // extract class type out of new, new array and new multi array
                    instantiateVisitor.init();
                    rightOp.accept(instantiateVisitor);
                    ClassType newTargetClass = instantiateVisitor.getResult();
                    // check if class type is the same as in the field which could be on the left op
                    if (newTargetClass != null && !newTargetClass.equals(targetClass)) {
                      if (!(newTargetClass
                              .getFullyQualifiedName()
                              .equals(
                                  sourceMethodSignature.getDeclClassType().getFullyQualifiedName())
                          && id.isStaticInitializerSubSignature(sourceMethodSubSignature))) {
                        potentialClinitCalls.putAll(
                            findStaticInitializerCalls(
                                sourceMethod,
                                body,
                                callFilter,
                                newTargetClass,
                                invokableStmt,
                                table));
                      }
                    }
                  }
                }
              }
              visitedBlocks.add(basicBlock);
            });
    return potentialClinitCalls;
  }

  /**
   * Collects all potential static initializer calls of the given targetClass. An edge from the
   * sourceSig to all clinit methods of the targetClass and Superclasses will be added to the
   * MultiMap of potential static initializer calls.
   *
   * @param sourceMethod the source method causing the static initializer call
   * @param body the body of the source method
   * @param callFilter the statements whose calls are resolved
   * @param targetClass the class that is statically initialized
   * @param invokableStmt the statement causing the call
   * @param clinitCallTable a table tracking initialized classes per block. Rows represent class
   *     types, columns represent blocks, and a true value indicates the class has a static
   *     initializer call within or prior to that block
   * @return a multimap of newly discovered potential static initializer calls
   */
  private ArrayListMultimap<ClassType, Call> findStaticInitializerCalls(
      SootMethod sourceMethod,
      Body body,
      CallFilter callFilter,
      ClassType targetClass,
      InvokableStmt invokableStmt,
      Table<ClassType, BasicBlock<?>, Boolean> clinitCallTable) {

    ArrayListMultimap<ClassType, Call> potentialClinitCalls = ArrayListMultimap.create();
    if (!callFilter.resolves(invokableStmt)) {
      return potentialClinitCalls;
    }

    ControlFlowGraph<?> cfg = body.getControlFlowGraph();
    BasicBlock<?> currentBlock = cfg.getBlockOf(invokableStmt);
    MethodSignature sourceSig = sourceMethod.getSignature();

    // static initializer call of class + all superclasses
    staticInitializersOf(targetClass).stream()
        // eliminates self-calls caused by superClasses
        .filter(targetSig -> !targetSig.equals(sourceSig))
        .forEach(
            targetSig -> {
              if (virtualCallResolver.tryAdvanceCall(sourceMethod, targetSig, invokableStmt)
                  == ExplorationVerdict.STOP) {
                return;
              }
              ClassType targetClassType = targetSig.getDeclClassType();

              if (clinitCallTable.get(targetClassType, currentBlock) == null
                  || clinitCallTable.get(targetClassType, currentBlock) == Boolean.FALSE) {
                clinitCallTable.put(targetClassType, currentBlock, Boolean.TRUE);
                Call callToAdd = new Call(sourceSig, targetSig, invokableStmt);
                potentialClinitCalls.put(targetClassType, callToAdd);
              }
            });
    return potentialClinitCalls;
  }

  /**
   * The existing static initializers that initializing the class runs: its own and those of its
   * superclasses, e.g. when the class is instantiated or loaded reflectively.
   *
   * @param classType the class that is initialized
   * @return the signatures of the static initializers, of the class first
   */
  @NonNull
  public List<MethodSignature> staticInitializersOf(@NonNull ClassType classType) {
    return Stream.concat(Stream.of(classType), typeHierarchy.superClassesOf(classType))
        .map(type -> view.getIdentifierFactory().getStaticInitializerSignature(type))
        .filter(signature -> view.getMethod(signature).isPresent())
        .toList();
  }

  /**
   * Returns the first visited block from a list of predecessor blocks or null if none are found.
   *
   * @param preBlocks list of all predecessor blocks
   * @param visitedBlocks set of fully processed blocks (all stmts have been iterated)
   */
  private BasicBlock<?> findFirstVisitedPredBlock(
      List<?> preBlocks, Set<BasicBlock<?>> visitedBlocks) {
    BasicBlock<?> firstPreBlock;
    for (Object preBlock : preBlocks) {
      firstPreBlock = (BasicBlock<?>) preBlock;
      if (visitedBlocks.contains(firstPreBlock)) {
        return firstPreBlock;
      }
    }
    return null;
  }
}
