package io.github.yashhkataria.flagpole.sdk;

/** The last change this client has applied: which database, and the change's number there. */
record Position(String db, long seq) {

  /** Reads an event's id, {@code <db>-<seq>}; null if it isn't one. */
  static Position parse(String id) {
    int dash = id.lastIndexOf('-');
    try {
      return dash <= 0
          ? null
          : new Position(id.substring(0, dash), Long.parseLong(id.substring(dash + 1)));
    } catch (NumberFormatException e) {
      return null;
    }
  }

  @Override
  public String toString() {
    return db + "-" + seq;
  }
}
