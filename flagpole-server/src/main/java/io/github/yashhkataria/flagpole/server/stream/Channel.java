package io.github.yashhkataria.flagpole.server.stream;

import io.github.yashhkataria.flagpole.server.sdkapi.Snapshot;
import io.github.yashhkataria.flagpole.server.store.ChangeEvents.Event;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * One environment's open streams, its latest state and its recent changes. Joining and publishing
 * exclude each other, so an app gets every change exactly once: either in what it is sent on
 * joining, or afterwards.
 */
final class Channel {

  /** An app further behind than this gets everything instead. */
  static final int MAX_RECENT = 1_000;

  private record Sent(long seq, Message message) {}

  /** Held while reading history from Postgres, so publishing never waits for that. */
  final Object historyLock = new Object();

  private final Set<Connection> connections = new HashSet<>();

  /** Changes up to the current state, without gaps, oldest first. */
  private final Deque<Sent> recent = new ArrayDeque<>();

  private Snapshot current;
  private Message put; // of `current`, built when first needed
  private boolean historyAdded;

  /** What a new connection has to be sent first. */
  record Joined(Connection connection, List<Message> first) {}

  synchronized void publish(Snapshot snapshot, List<Event> changes) {
    boolean continues = current != null && changes != null;
    current = snapshot;
    put = null;
    if (!continues) {
      recent.clear();
      historyAdded = false;
      if (!connections.isEmpty()) {
        sendAll(put());
      }
      return;
    }
    for (Event event : changes) {
      Message message = Message.change(snapshot.db(), event);
      recent.addLast(new Sent(event.seq(), message));
      if (recent.size() > MAX_RECENT) {
        recent.removeFirst();
      }
      sendAll(message);
    }
  }

  private void sendAll(Message message) {
    connections.forEach(c -> c.send(message));
    connections.removeIf(Connection::isClosed);
  }

  /** True if the app has a later change than this replica: one of them is out of date. */
  synchronized boolean isBehind(Position position) {
    return position != null && position.db().equals(current.db()) && position.seq() > current.seq();
  }

  /** True if older changes from Postgres would let this app catch up without a full copy. */
  synchronized boolean needsHistory(Position position) {
    return !historyAdded
        && position != null
        && position.db().equals(current.db())
        && position.seq() < oldestReachable()
        && current.seq() - position.seq() <= MAX_RECENT;
  }

  /**
   * Puts changes read from Postgres in front of the ones this replica saw itself.
   *
   * @param older may be empty, if they couldn't be read: then it isn't tried again for every app
   */
  synchronized void addHistory(String db, List<Event> older) {
    if (!db.equals(current.db())) {
      return;
    }
    historyAdded = true;
    for (Event event : older.reversed()) {
      long next = oldestReachable();
      if (event.seq() == next && recent.size() < MAX_RECENT) {
        recent.addFirst(new Sent(event.seq(), Message.change(db, event)));
      }
    }
  }

  /** The oldest position from which {@link #recent} leads to the current state. */
  private long oldestReachable() {
    return recent.isEmpty() ? current.seq() : recent.getFirst().seq() - 1;
  }

  /**
   * Adds a connection.
   *
   * @param position the last change the app has, or null
   * @param trustAhead whether an app that is ahead of this replica is right (Postgres couldn't be
   *     asked) and should simply wait for this replica to catch up
   */
  synchronized Joined join(Position position, boolean trustAhead) {
    Connection connection = new Connection();
    connections.add(connection);
    boolean known = position != null && position.db().equals(current.db());
    if (known && position.seq() > current.seq() && trustAhead) {
      return new Joined(connection, List.of());
    }
    if (known && position.seq() <= current.seq() && position.seq() >= oldestReachable()) {
      List<Message> missed = new ArrayList<>();
      for (Sent sent : recent) {
        if (sent.seq() > position.seq()) {
          missed.add(sent.message());
        }
      }
      return new Joined(connection, missed);
    }
    return new Joined(connection, List.of(put()));
  }

  synchronized void leave(Connection connection) {
    connections.remove(connection);
  }

  synchronized void closeAll() {
    connections.forEach(Connection::close);
  }

  synchronized Position position() {
    return new Position(current.db(), current.seq());
  }

  private Message put() {
    if (put == null) {
      put = Message.put(current);
    }
    return put;
  }
}
