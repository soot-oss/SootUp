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
import org.jspecify.annotations.NonNull;
import sootup.core.signatures.MethodSignature;

/**
 * Models the flow of objects through JDK methods that have no body to analyze. Without such a
 * model, e.g. the values of a {@code ConcurrentHashMap} are missing, as it stores its entries with
 * {@code Unsafe}. See {@link SparkBuilder#nativeMethodModels(List)}.
 */
public interface NativeMethodModel {

  /** Whether calls of {@code callee} are modeled. */
  boolean appliesTo(@NonNull MethodSignature callee);

  /** Adds the flows of a call for whose callee {@link #appliesTo} holds. */
  void addFlows(@NonNull NativeCall call);

  /**
   * The default models, like Soot's {@code simulate-natives}:
   *
   * <ul>
   *   <li>accesses of fields and array elements through {@code Unsafe}, {@code VarHandle} and
   *       {@code AtomicReferenceFieldUpdater}, and {@code Unsafe.allocateInstance};
   *   <li>{@code System.arraycopy};
   *   <li>{@code Object.clone}, also on arrays;
   *   <li>{@code Thread.currentThread}.
   * </ul>
   */
  @NonNull
  static List<NativeMethodModel> jdk() {
    return List.of(
        new UnsafeModel(),
        new FieldHandleModel(),
        new ArrayCopyModel(),
        new ObjectCloneModel(),
        new CurrentThreadModel());
  }
}
