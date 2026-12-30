package io.github.yashhkataria.flagpole.server.sdkapi;

import io.github.yashhkataria.flagpole.json.FlagJson;
import io.github.yashhkataria.flagpole.server.store.ChangeEvents;
import io.github.yashhkataria.flagpole.server.store.ChangeEvents.Event;
import io.github.yashhkataria.flagpole.server.store.ChangeEvents.Head;
import io.github.yashhkataria.flagpole.server.store.FlagStore;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * This replica's in-memory snapshots (design section 8). They follow Postgres through the change
 * log: right after a commit on this replica, and every few seconds as a safety net. They keep being
 * served when Postgres is down.
 */
@Component
@Order(2) // after the seed files
public class Snapshots implements ApplicationRunner {

  /** Further behind than this, loading everything is cheaper than replaying. */
  static final int MAX_REPLAY = 1_000;

  private record Key(String project, String env) {}

  /** Hears about every new snapshot, in order. Must be quick: it runs while refreshing. */
  public interface Listener {
    /**
     * @param changes what turned the previous snapshot into this one, in order; null if it was
     *     loaded as a whole, so anything may be different
     */
    void changed(String project, String env, Snapshot snapshot, List<Event> changes);
  }

  private static final Logger log = LoggerFactory.getLogger(Snapshots.class);

  private final ChangeEvents events;
  private final FlagStore flags;
  private final List<Listener> listeners;
  private final TransactionTemplate consistentRead;
  private final Map<Key, Snapshot> snapshots = new ConcurrentHashMap<>();
  private volatile boolean loaded;

  Snapshots(
      ChangeEvents events,
      FlagStore flags,
      List<Listener> listeners,
      PlatformTransactionManager transactions) {
    this.events = events;
    this.flags = flags;
    this.listeners = List.copyOf(listeners);
    this.consistentRead = new TransactionTemplate(transactions);
    consistentRead.setReadOnly(true);
    // The sequence number and the flags must come from the same moment.
    consistentRead.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
  }

  @Override
  public void run(ApplicationArguments args) {
    poll();
  }

  @Scheduled(
      initialDelayString = "${flagpole.snapshot.refresh-interval}",
      fixedDelayString = "${flagpole.snapshot.refresh-interval}")
  void poll() {
    try {
      refresh();
    } catch (DataAccessException | TransactionException e) {
      log.warn("could not refresh snapshots; serving the last ones", e);
    }
  }

  /** Brings every environment up to date with Postgres. */
  synchronized void refresh() {
    events.heads().forEach(this::follow);
    loaded = true;
  }

  /**
   * Brings one environment up to date, so a save costs the same however many projects there are.
   *
   * @return false if Postgres couldn't be asked; the last snapshot stays
   */
  public synchronized boolean refresh(String project, String env) {
    try {
      events.head(project, env).ifPresent(this::follow);
      return true;
    } catch (DataAccessException | TransactionException e) {
      log.atWarn()
          .addKeyValue("project", project)
          .addKeyValue("env", env)
          .setCause(e)
          .log("could not refresh a snapshot; serving the last one");
      return false;
    }
  }

  private void follow(Head head) {
    Key key = new Key(head.projectKey(), head.envId());
    Snapshot current = snapshots.get(key);
    boolean sameDatabase = current != null && current.db().equals(head.db());
    if (sameDatabase && current.seq() == head.sequence()) {
      return;
    }
    Snapshot next = null;
    List<Event> missed = null;
    // A lower number than ours means the database was restored.
    long behind = sameDatabase ? head.sequence() - current.seq() : -1;
    if (behind > 0 && behind <= MAX_REPLAY) {
      missed = events.after(key.project(), key.env(), current.seq(), MAX_REPLAY);
      next = missed.isEmpty() ? null : current.apply(missed);
    }
    if (next == null) {
      missed = null;
      next = load(key);
    }
    snapshots.put(key, next);
    for (Listener listener : listeners) {
      listener.changed(key.project(), key.env(), next, missed);
    }
  }

  private Snapshot load(Key key) {
    Snapshot snapshot =
        consistentRead.execute(
            status -> {
              Head head = events.head(key.project(), key.env()).orElseThrow();
              TreeMap<String, String> all = new TreeMap<>();
              for (var f : flags.list(key.project(), key.env())) {
                all.put(f.flag().key(), FlagJson.writeForSdk(f.flag(), f.config()).toString());
              }
              return new Snapshot(head.db(), head.sequence(), all);
            });
    log.atInfo()
        .addKeyValue("project", key.project())
        .addKeyValue("env", key.env())
        .addKeyValue("seq", snapshot.seq())
        .log("snapshot loaded");
    return snapshot;
  }

  /** False until the first successful load. */
  public boolean isLoaded() {
    return loaded;
  }

  Optional<Snapshot> get(String project, String env) {
    return Optional.ofNullable(snapshots.get(new Key(project, env)));
  }
}
