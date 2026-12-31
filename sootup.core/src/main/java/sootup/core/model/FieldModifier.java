// Incomplete class

package sootup.core.model;

/*-
 * #%L
 * Soot - a J*va Optimization Framework
 * %%
 * Copyright (C) 1997-2020 Raja Vallee-Rai, Jan Martin Persch, Christian BrÃ¼ggemann and others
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

import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import org.jspecify.annotations.NonNull;

/**
 * An Enum that provides static methods and constants to represent and work with with Java modifiers
 * (ie public, final,...) Represents Java modifiers that can be packed and combined via EnumSet and
 * methods to query these.
 */
public enum FieldModifier {
  PUBLIC(0x0001),
  PRIVATE(0x0002),
  PROTECTED(0x0004),
  STATIC(0x0008),
  FINAL(0x0010),
  VOLATILE(0x0040),
  TRANSIENT(0x0080),
  SYNTHETIC(0x1000),
  ENUM(0x4000);

  private final int bytecode;

  FieldModifier(int i) {
    bytecode = i;
  }

  public static boolean isFinal(@NonNull Set<FieldModifier> m) {
    return m.contains(FINAL);
  }

  public static boolean isPrivate(@NonNull Set<FieldModifier> m) {
    return m.contains(PRIVATE);
  }

  public static boolean isProtected(@NonNull Set<FieldModifier> m) {
    return m.contains(PROTECTED);
  }

  public static boolean isPublic(@NonNull Set<FieldModifier> m) {
    return m.contains(PUBLIC);
  }

  public static boolean isStatic(@NonNull Set<FieldModifier> m) {
    return m.contains(STATIC);
  }

  public static boolean isTransient(@NonNull Set<FieldModifier> m) {
    return m.contains(TRANSIENT);
  }

  public static boolean isVolatile(@NonNull Set<FieldModifier> m) {
    return m.contains(VOLATILE);
  }

  public static boolean isEnum(@NonNull Set<FieldModifier> m) {
    return m.contains(ENUM);
  }

  public static boolean isSynthetic(@NonNull Set<FieldModifier> m) {
    return m.contains(SYNTHETIC);
  }

  /**
   * Rejects combinations no valid class file can hold (JVMS 4.5): more than one access flag, or
   * final together with volatile.
   *
   * @throws IllegalArgumentException on an illegal combination
   */
  public static void checkWellFormed(@NonNull Set<FieldModifier> m) {
    if ((isPublic(m) ? 1 : 0) + (isPrivate(m) ? 1 : 0) + (isProtected(m) ? 1 : 0) > 1) {
      throw new IllegalArgumentException(
          "Field may have at most one of public, protected, private: " + m);
    }
    if (isFinal(m) && isVolatile(m)) {
      throw new IllegalArgumentException("Field may not be both final and volatile: " + m);
    }
  }

  /**
   * Converts the given modifiers to their string representation, in canonical form.
   *
   * @param m a modifier set
   * @return a textual representation of the modifiers.
   */
  @NonNull
  public static String toString(@NonNull Set<FieldModifier> m) {
    StringBuilder builder = new StringBuilder();

    if (isPublic(m)) {
      builder.append("public ");
    } else if (isPrivate(m)) {
      builder.append("private ");
    } else if (isProtected(m)) {
      builder.append("protected ");
    }

    if (isStatic(m)) {
      builder.append("static ");
    }

    if (isFinal(m)) {
      builder.append("final ");
    }

    if (isVolatile(m)) {
      builder.append("volatile ");
    }

    if (isTransient(m)) {
      builder.append("transient ");
    }

    if (isEnum(m)) {
      builder.append("enum ");
    }

    // trim
    final int lastCharPos = builder.length() - 1;
    if (lastCharPos > 0) {
      builder.setLength(lastCharPos);
    }
    return builder.toString();
  }

  @NonNull
  // depends on the natural order of the Enums!
  public static String toString(@NonNull EnumSet<FieldModifier> m) {
    return m.stream()
        .map((mod) -> mod.name().toLowerCase(Locale.ROOT))
        .collect(Collectors.joining(" "));
  }

  /**
   * @return the bytecode of this Modifier.
   */
  public int getBytecode() {
    return bytecode;
  }
}
