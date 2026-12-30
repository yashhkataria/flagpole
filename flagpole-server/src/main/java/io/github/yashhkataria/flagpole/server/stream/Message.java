package io.github.yashhkataria.flagpole.server.stream;

import io.github.yashhkataria.flagpole.server.sdkapi.Snapshot;
import io.github.yashhkataria.flagpole.server.store.ChangeEvents.Event;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import tools.jackson.databind.node.JsonNodeFactory;

/**
 * One server-sent event as bytes. Built once and shared by every connection it is sent to; a large
 * snapshot isn't even copied. JSON has no line breaks here, so one {@code data:} line is enough.
 */
record Message(byte[] head, byte[] data) {

  /** Keeps the connection visibly alive; not an event. */
  static final Message PING = new Message(utf8(": ping"), new byte[0]);

  private static final byte[] END = utf8("\n\n");

  /** Everything: what an app gets first, or when it can't be told only what changed. */
  static Message put(Snapshot snapshot) {
    return of("put", new Position(snapshot.db(), snapshot.seq()), snapshot.body());
  }

  /** One flag's new state, or that it is gone. */
  static Message change(String db, Event event) {
    Position position = new Position(db, event.seq());
    return event.payload() == null
        ? of("delete", position, utf8(keyOf(event)))
        : of("patch", position, utf8(event.payload()));
  }

  private static String keyOf(Event event) {
    return JsonNodeFactory.instance.objectNode().put("key", event.flagKey()).toString();
  }

  private static Message of(String name, Position id, byte[] data) {
    return new Message(utf8("event: " + name + "\nid: " + id + "\ndata: "), data);
  }

  void writeTo(OutputStream out) throws IOException {
    out.write(head);
    out.write(data);
    out.write(END);
  }

  private static byte[] utf8(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }
}
