package io.github.yashhkataria.flagpole.server.sdkapi;

import io.github.yashhkataria.flagpole.server.store.ChangeEvents.Event;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * Every active flag of one environment as of change {@code seq}. Immutable: applying changes makes
 * a new one, so requests read it without locks. The response body is built once per change.
 */
final class Snapshot {

  private final long seq;
  private final SortedMap<String, String> flags; // key → the flag's JSON
  private final byte[] body;

  Snapshot(long seq, SortedMap<String, String> flags) {
    this.seq = seq;
    this.flags = Collections.unmodifiableSortedMap(flags);
    this.body =
        ("{\"seq\":" + seq + ",\"flags\":[" + String.join(",", flags.values()) + "]}")
            .getBytes(StandardCharsets.UTF_8);
  }

  long seq() {
    return seq;
  }

  byte[] body() {
    return body;
  }

  /**
   * This snapshot with later changes applied, or null if a change is missing in between (old ones
   * are deleted), in which case the caller must load everything again.
   */
  Snapshot apply(List<Event> events) {
    TreeMap<String, String> next = new TreeMap<>(flags);
    long last = seq;
    for (Event e : events) {
      if (e.seq() != last + 1) {
        return null;
      }
      last = e.seq();
      if (e.payload() == null) {
        next.remove(e.flagKey());
      } else {
        next.put(e.flagKey(), e.payload());
      }
    }
    return new Snapshot(last, next);
  }
}
