package sootup.core.types;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

public class PrimitiveTypeWideningTest {

  private static final List<PrimitiveType> TYPES =
      List.of(
          PrimitiveType.getBoolean(),
          PrimitiveType.getByte(),
          PrimitiveType.getShort(),
          PrimitiveType.getChar(),
          PrimitiveType.getInt(),
          PrimitiveType.getLong(),
          PrimitiveType.getFloat(),
          PrimitiveType.getDouble());

  private static Set<String> wideningTargets(PrimitiveType type) {
    return TYPES.stream()
        .filter(type::isWideningTo)
        .map(PrimitiveType::getName)
        .collect(Collectors.toSet());
  }

  /** The 19 widening primitive conversions of JLS 5.1.2. */
  @Test
  public void wideningConversionsAreThoseOfTheJls() {
    assertEquals(Set.of(), wideningTargets(PrimitiveType.getBoolean()));
    assertEquals(
        Set.of("short", "int", "long", "float", "double"),
        wideningTargets(PrimitiveType.getByte()));
    assertEquals(
        Set.of("int", "long", "float", "double"), wideningTargets(PrimitiveType.getShort()));
    assertEquals(
        Set.of("int", "long", "float", "double"), wideningTargets(PrimitiveType.getChar()));
    assertEquals(Set.of("long", "float", "double"), wideningTargets(PrimitiveType.getInt()));
    assertEquals(Set.of("float", "double"), wideningTargets(PrimitiveType.getLong()));
    assertEquals(Set.of("double"), wideningTargets(PrimitiveType.getFloat()));
    assertEquals(Set.of(), wideningTargets(PrimitiveType.getDouble()));
  }
}
