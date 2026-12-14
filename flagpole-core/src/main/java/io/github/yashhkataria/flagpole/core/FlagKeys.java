package io.github.yashhkataria.flagpole.core;

import java.util.regex.Pattern;

/** Rules for flag keys (design section 3): {@code ^[a-z0-9][a-z0-9-]{1,63}$}. */
public final class FlagKeys {

  private static final Pattern KEY = Pattern.compile("^[a-z0-9][a-z0-9-]{1,63}$");

  private FlagKeys() {}

  /** Returns true if {@code key} is a valid flag key; null is never valid. */
  public static boolean isValid(String key) {
    return key != null && KEY.matcher(key).matches();
  }
}
