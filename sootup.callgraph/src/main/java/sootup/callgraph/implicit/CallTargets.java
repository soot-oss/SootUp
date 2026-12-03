package sootup.callgraph.implicit;

/*-
 * #%L
 * Soot - a J*va Optimization Framework
 * %%
 * Copyright (C) 2026 Hazem Gamal and others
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

import java.util.Set;
import org.jspecify.annotations.NonNull;
import sootup.core.signatures.MethodSignature;

/**
 * What an analysis knows about the methods that a call dispatches to, see {@link
 * ImplicitCallContext#callTargets}.
 */
public sealed interface CallTargets {

  /**
   * The analysis knows the receivers of the call, and the call dispatches to these methods. An
   * empty set means that no receiver is known yet, e.g. in RTA before a class of the receiver is
   * instantiated, or in a points-to analysis before an allocation reaches the receiver; the
   * analysis asks again when the call gets targets.
   *
   * @param targets the methods that the call dispatches to
   */
  record Known(@NonNull Set<MethodSignature> targets) implements CallTargets {
    public Known {
      targets = Set.copyOf(targets);
    }
  }

  /**
   * The analysis cannot know the receivers of the call: it gives no targets, or it has finished and
   * no receiver of the call was found, e.g. one that code it does not analyze creates.
   */
  record Unknown() implements CallTargets {}

  /** The given targets, see {@link Known} */
  @NonNull
  static CallTargets known(@NonNull Set<MethodSignature> targets) {
    return new Known(targets);
  }

  /** Unknown targets, see {@link Unknown} */
  @NonNull
  static CallTargets unknown() {
    return UNKNOWN;
  }

  /** The instance returned by {@link #unknown()} */
  Unknown UNKNOWN = new Unknown();
}
