package io.github.yashhkataria.flagpole.server.stream;

import io.github.yashhkataria.flagpole.server.FlagPoleProperties;
import io.github.yashhkataria.flagpole.server.sdkapi.Snapshot;
import io.github.yashhkataria.flagpole.server.sdkapi.Snapshots;
import io.github.yashhkataria.flagpole.server.store.ChangeEvents;
import io.github.yashhkataria.flagpole.server.store.ChangeEvents.Event;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

/**
 * This replica's open streams (design section 8). Snapshots report each change here, and it goes to
 * every app connected to that environment.
 */
@Component
class Streams implements Snapshots.Listener, SmartLifecycle {

  private record Key(String project, String env) {}

  private static final Logger log = LoggerFactory.getLogger(Streams.class);

  private final Map<Key, Channel> channels = new ConcurrentHashMap<>();
  private final ChangeEvents events;
  private final Semaphore free;
  private volatile boolean open;

  Streams(ChangeEvents events, FlagPoleProperties properties) {
    this.events = events;
    this.free = new Semaphore(properties.stream().maxConnections());
  }

  @Override
  public void changed(String project, String env, Snapshot snapshot, List<Event> changes) {
    channels.computeIfAbsent(new Key(project, env), k -> new Channel()).publish(snapshot, changes);
  }

  Optional<Channel> channel(String project, String env) {
    return Optional.ofNullable(channels.get(new Key(project, env)));
  }

  /** Takes one of the limited places; false if there is none, or the server is stopping. */
  boolean enter() {
    return open && free.tryAcquire();
  }

  void exit() {
    free.release();
  }

  boolean isOpen() {
    return open;
  }

  /**
   * If this app needs them, reads the changes from before this replica started, once per
   * environment: after a restart every app reconnects, and a few small changes are much less to
   * send than everything.
   */
  void addHistory(String project, String env, Channel channel, Position position) {
    if (!channel.needsHistory(position)) {
      return;
    }
    synchronized (channel.historyLock) {
      if (!channel.needsHistory(position)) {
        return; // another app's request has read them
      }
      Position now = channel.position();
      List<Event> older = List.of();
      try {
        long from = Math.max(0, now.seq() - Channel.MAX_RECENT);
        older = events.after(project, env, from, Channel.MAX_RECENT);
      } catch (DataAccessException e) {
        log.warn("could not read earlier changes; apps get a full copy", e);
      }
      channel.addHistory(now.db(), older);
    }
  }

  @Override
  public void start() {
    open = true;
  }

  /**
   * Runs before the web server stops: it would wait for these requests, which never end. The apps
   * reconnect to another replica at once.
   */
  @Override
  public void stop() {
    open = false;
    channels.values().forEach(Channel::closeAll);
  }

  @Override
  public boolean isRunning() {
    return open;
  }

  @Override
  public int getPhase() {
    return DEFAULT_PHASE; // the last to start and the first to stop
  }
}
