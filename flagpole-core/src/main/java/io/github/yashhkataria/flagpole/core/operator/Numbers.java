package io.github.yashhkataria.flagpole.core.operator;

import java.util.regex.Pattern;

/** Strict number parsing for condition values: JSON number syntax only, finite. */
public final class Numbers {

  private static final Pattern JSON_NUMBER =
      Pattern.compile("-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?");

  private Numbers() {}

  /**
   * The value of {@code text}, or null if it isn't a finite JSON-style number. Rejects what {@link
   * Double#parseDouble} would accept but other languages wouldn't: {@code "NaN"}, {@code
   * "Infinity"}, {@code "0x10"}, {@code " 1"}, {@code "1d"}.
   */
  public static Double parse(String text) {
    if (text == null || text.length() > 64 || !JSON_NUMBER.matcher(text).matches()) {
      return null;
    }
    double value = Double.parseDouble(text);
    if (!Double.isFinite(value)) {
      return null;
    }
    return value == 0.0 ? 0.0 : value; // -0 and 0 are the same number
  }
}
