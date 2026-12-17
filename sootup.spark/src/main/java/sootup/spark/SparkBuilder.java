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

import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import lombok.NonNull;
import sootup.callgraph.CallGraph;
import sootup.callgraph.implicit.ImplicitCallModel;
import sootup.callgraph.invokedynamic.DynamicInvokeResolver;
import sootup.callgraph.reflection.ReflectionModel;
import sootup.callgraph.scope.CallResolver;
import sootup.callgraph.scope.DefaultCallResolver;
import sootup.callgraph.scope.VirtualCallResolver;
import sootup.core.signatures.MethodSignature;
import sootup.core.views.View;

/** Builds a {@link Spark}; each setting that is not set keeps its default. */
public final class SparkBuilder {

  private View view;
  @NonNull private List<MethodSignature> entryPoints = List.of();
  @NonNull private SparkOptions sparkOptions = SparkOptions.defaultOptions();
  private CallGraph callGraph;
  @NonNull private ReflectionModel reflectionModel = ReflectionModel.none();

  @NonNull
  private DynamicInvokeResolver dynamicInvokeResolver =
      DynamicInvokeResolver.bootstrapMethodHandles();

  @NonNull private ImplicitCallModel implicitCallModel = ImplicitCallModel.threadStart();
  @NonNull private List<NativeMethodModel> nativeMethodModels = NativeMethodModel.jdk();

  /** The call resolver for the view, as the default depends on it */
  @NonNull private Function<View, CallResolver> callResolver = DefaultCallResolver::new;

  @NonNull private VirtualCallResolver virtualCallResolver = VirtualCallResolver.all();
  private boolean seedEntryPointClinits = true;

  SparkBuilder() {}

  /** The view to analyze; required */
  @NonNull
  public SparkBuilder view(@NonNull View view) {
    this.view = view;
    return this;
  }

  /** The entry points; required unless a {@code callGraph} is given */
  @NonNull
  public SparkBuilder entryPoints(@NonNull List<MethodSignature> entryPoints) {
    this.entryPoints = entryPoints;
    return this;
  }

  /** Default: {@link SparkOptions#defaultOptions()} */
  @NonNull
  public SparkBuilder sparkOptions(@NonNull SparkOptions sparkOptions) {
    this.sparkOptions = sparkOptions;
    return this;
  }

  /** The call graph to build the PAG on; default: none, so that Spark builds it */
  @NonNull
  public SparkBuilder callGraph(@NonNull CallGraph callGraph) {
    this.callGraph = callGraph;
    return this;
  }

  /** Default: {@link ReflectionModel#none()} */
  @NonNull
  public SparkBuilder reflectionModel(@NonNull ReflectionModel reflectionModel) {
    this.reflectionModel = reflectionModel;
    return this;
  }

  /** Default: {@link DynamicInvokeResolver#bootstrapMethodHandles()} */
  @NonNull
  public SparkBuilder dynamicInvokeResolver(@NonNull DynamicInvokeResolver dynamicInvokeResolver) {
    this.dynamicInvokeResolver = dynamicInvokeResolver;
    return this;
  }

  /** Default: {@link ImplicitCallModel#threadStart()} */
  @NonNull
  public SparkBuilder implicitCallModel(@NonNull ImplicitCallModel implicitCallModel) {
    this.implicitCallModel = implicitCallModel;
    return this;
  }

  /**
   * How objects flow through JDK methods without a body to analyze; an empty list models none.
   * Default: {@link NativeMethodModel#jdk()}
   */
  @NonNull
  public SparkBuilder nativeMethodModels(@NonNull List<NativeMethodModel> nativeMethodModels) {
    this.nativeMethodModels = nativeMethodModels;
    return this;
  }

  /** Default: the {@link DefaultCallResolver} of the view */
  @NonNull
  public SparkBuilder callResolver(@NonNull CallResolver callResolver) {
    this.callResolver = view -> callResolver;
    return this;
  }

  /** Default: {@link VirtualCallResolver#all()} */
  @NonNull
  public SparkBuilder virtualCallResolver(@NonNull VirtualCallResolver virtualCallResolver) {
    this.virtualCallResolver = virtualCallResolver;
    return this;
  }

  /** Default: {@code true} */
  @NonNull
  public SparkBuilder seedEntryPointClinits(boolean seedEntryPointClinits) {
    this.seedEntryPointClinits = seedEntryPointClinits;
    return this;
  }

  @NonNull
  public Spark build() {
    Objects.requireNonNull(view, "view is required");
    return new Spark(
        new Solver(
            view,
            entryPoints,
            sparkOptions,
            callGraph,
            reflectionModel,
            dynamicInvokeResolver,
            implicitCallModel,
            nativeMethodModels,
            callResolver.apply(view),
            virtualCallResolver,
            seedEntryPointClinits));
  }
}
