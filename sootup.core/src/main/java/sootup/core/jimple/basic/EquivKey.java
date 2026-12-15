package sootup.core.jimple.basic;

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

import org.jspecify.annotations.NonNull;

/**
 * A value as a hash key by its Jimple equivalence: two keys are equal if their values are {@link
 * EquivTo#equivTo equivalent}, and hashed by {@link EquivTo#equivHashCode}. E.g. two invoke
 * expressions that are different objects, but have the same base, method and arguments, are the
 * same key.
 *
 * @param value the value
 * @param <T> the type of the value
 */
public record EquivKey<T extends EquivTo>(@NonNull T value) {

  @Override
  public boolean equals(Object o) {
    return o instanceof EquivKey<?> other && value.equivTo(other.value);
  }

  @Override
  public int hashCode() {
    return value.equivHashCode();
  }
}
