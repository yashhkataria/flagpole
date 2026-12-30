package io.github.yashhkataria.flagpole.server.sdkapi;

import io.github.yashhkataria.flagpole.server.store.ChangeEvents.Event;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * Every active flag of one environment as of change {@code seq}. Immutable: applying changes makes
 * a new one, so requests never see one half-way.
 */
public final class Snapshot {

  private final String db;
  private final long seq;
  private final SortedMap<String, String> flags; // key → the flag's JSON

  /** Built when first asked for: with streaming, most changes happen without anyone needing it. */
  private byte[] body;

  private String etag;

  Snapshot(String db, long seq, SortedMap<String, String> flags) {
    this.db = db;
    this.seq = seq;
    this.flags = Collections.unmodifiableSortedMap(flags);
  }

  /** Which database {@link #seq} counts in. */
  public String db() {
    return db;
  }

  public long seq() {
    return seq;
  }

  /** {@code {db, seq, flags}} as UTF-8 JSON on one line. Shared: don't modify. */
  public synchronized byte[] body() {
    if (body == null) {
      body =
          ("{\"db\":\""
                  + db
                  + "\",\"seq\":"
                  + seq
                  + ",\"flags\":["
                  + String.join(",", flags.values())
                  + "]}")
              .getBytes(StandardCharsets.UTF_8);
    }
    return body;
  }

  /**
   * The change number plus a fingerprint of the content. The number alone isn't enough: a database
   * that was reset reuses numbers, and an app would keep its old flags forever.
   */
  synchronized String etag() {
    if (etag == null) {
      etag = "\"" + seq + "-" + fingerprint(body()) + "\"";
    }
    return etag;
  }

  private static String fingerprint(byte[] body) {
    try {
      byte[] hash = MessageDigest.getInstance("SHA-256").digest(body);
      return HexFormat.of().formatHex(hash, 0, 8);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e); // every JDK has SHA-256
    }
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
    return new Snapshot(db, last, next);
  }
}
