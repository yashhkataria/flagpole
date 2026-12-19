package io.github.yashhkataria.flagpole.core.operator;

import java.util.List;

/**
 * A Semantic Versioning 2.0.0 version (https://semver.org), compared by precedence: build metadata
 * is ignored, and a pre-release sorts before its release ({@code 1.0.0-rc.1 < 1.0.0}). Parsing is
 * strict: no leading {@code v}, no leading zeros, no missing parts.
 */
public record SemVer(long major, long minor, long patch, List<String> preRelease)
    implements Comparable<SemVer> {

  public SemVer {
    preRelease = List.copyOf(preRelease);
  }

  /** The version, or null if {@code text} isn't a valid SemVer 2.0 version. */
  public static SemVer parse(String text) {
    if (text == null || text.isEmpty() || text.length() > 256) {
      return null;
    }
    int plus = text.indexOf('+');
    String withoutBuild = plus < 0 ? text : text.substring(0, plus);
    if (plus >= 0 && !validIdentifiers(text.substring(plus + 1), false)) {
      return null;
    }
    int dash = withoutBuild.indexOf('-');
    String core = dash < 0 ? withoutBuild : withoutBuild.substring(0, dash);
    List<String> pre = List.of();
    if (dash >= 0) {
      String preText = withoutBuild.substring(dash + 1);
      if (!validIdentifiers(preText, true)) {
        return null;
      }
      pre = List.of(preText.split("\\.", -1));
    }
    String[] parts = core.split("\\.", -1);
    if (parts.length != 3) {
      return null;
    }
    long[] numbers = new long[3];
    for (int i = 0; i < 3; i++) {
      if (!isNumeric(parts[i]) || hasLeadingZero(parts[i]) || parts[i].length() > 18) {
        return null;
      }
      numbers[i] = Long.parseLong(parts[i]);
    }
    return new SemVer(numbers[0], numbers[1], numbers[2], pre);
  }

  @Override
  public int compareTo(SemVer other) {
    int c = Long.compare(major, other.major);
    if (c == 0) {
      c = Long.compare(minor, other.minor);
    }
    if (c == 0) {
      c = Long.compare(patch, other.patch);
    }
    if (c != 0) {
      return c;
    }
    // A version without a pre-release has higher precedence than one with.
    if (preRelease.isEmpty() || other.preRelease.isEmpty()) {
      return Boolean.compare(preRelease.isEmpty(), other.preRelease.isEmpty());
    }
    int shared = Math.min(preRelease.size(), other.preRelease.size());
    for (int i = 0; i < shared; i++) {
      c = compareIdentifier(preRelease.get(i), other.preRelease.get(i));
      if (c != 0) {
        return c;
      }
    }
    return Integer.compare(preRelease.size(), other.preRelease.size());
  }

  private static int compareIdentifier(String a, String b) {
    boolean aNum = isNumeric(a);
    boolean bNum = isNumeric(b);
    if (aNum && bNum) {
      // Numeric identifiers have no leading zeros, so longer means bigger.
      return a.length() != b.length() ? Integer.compare(a.length(), b.length()) : a.compareTo(b);
    }
    if (aNum != bNum) {
      return aNum ? -1 : 1; // numeric identifiers sort before alphanumeric ones
    }
    return a.compareTo(b); // ASCII order
  }

  private static boolean validIdentifiers(String text, boolean noLeadingZeros) {
    if (text.isEmpty()) {
      return false;
    }
    for (String id : text.split("\\.", -1)) {
      if (id.isEmpty()) {
        return false;
      }
      for (int i = 0; i < id.length(); i++) {
        char ch = id.charAt(i);
        boolean ok =
            (ch >= '0' && ch <= '9')
                || (ch >= 'a' && ch <= 'z')
                || (ch >= 'A' && ch <= 'Z')
                || ch == '-';
        if (!ok) {
          return false;
        }
      }
      if (noLeadingZeros && isNumeric(id) && hasLeadingZero(id)) {
        return false;
      }
    }
    return true;
  }

  private static boolean isNumeric(String s) {
    if (s.isEmpty()) {
      return false;
    }
    for (int i = 0; i < s.length(); i++) {
      if (s.charAt(i) < '0' || s.charAt(i) > '9') {
        return false;
      }
    }
    return true;
  }

  private static boolean hasLeadingZero(String digits) {
    return digits.length() > 1 && digits.charAt(0) == '0';
  }
}
