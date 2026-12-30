package io.github.yashhkataria.flagpole.server.stream;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The last change an app has: which database, and the change's number there. */
record Position(String db, long seq) {

  private static final Pattern FORMAT = Pattern.compile("([0-9a-f]{12})-([0-9]{1,18})");

  /** Reads a {@code Last-Event-ID}; null if there is none or it isn't one of ours. */
  static Position parse(String lastEventId) {
    if (lastEventId == null) {
      return null;
    }
    Matcher m = FORMAT.matcher(lastEventId.trim());
    return m.matches() ? new Position(m.group(1), Long.parseLong(m.group(2))) : null;
  }

  @Override
  public String toString() {
    return db + "-" + seq;
  }
}
