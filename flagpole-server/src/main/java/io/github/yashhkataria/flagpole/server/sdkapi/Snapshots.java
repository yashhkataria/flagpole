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

  private static final Logger log = LoggerFactory.getLogger(Snapshots.class);

  private final ChangeEvents events;
  private final FlagStore flags;
  private final TransactionTemplate consistentRead;
  private final Map<Key, Snapshot> snapshots = new ConcurrentHashMap<>();
  private volatile boolean loaded;

  Snapshots(ChangeEvents events, FlagStore flags, PlatformTransactionManager transactions) {
    this.events = events;
    this.flags = flags;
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
    for (Head head : events.heads()) {
      Key key = new Key(head.projectKey(), head.envId());
      Snapshot current = snapshots.get(key);
      if (current == null || current.seq() != head.sequence()) {
        snapshots.put(key, next(key, current, head.sequence()));
      }
    }
    loaded = true;
  }

  private Snapshot next(Key key, Snapshot current, long target) {
    // A lower number than ours means the database was reset or restored.
    if (current != null && target > current.seq() && target - current.seq() <= MAX_REPLAY) {
      List<Event> missed = events.after(key.project(), key.env(), current.seq(), MAX_REPLAY);
      Snapshot caughtUp = missed.isEmpty() ? null : current.apply(missed);
      if (caughtUp != null) {
        return caughtUp;
      }
    }
    return load(key);
  }

  private Snapshot load(Key key) {
    Snapshot snapshot =
        consistentRead.execute(
            status -> {
              long seq = events.sequence(key.project(), key.env());
              TreeMap<String, String> all = new TreeMap<>();
              for (var f : flags.list(key.project(), key.env())) {
                all.put(f.flag().key(), FlagJson.writeForSdk(f.flag(), f.config()).toString());
              }
              return new Snapshot(seq, all);
            });
    log.atInfo()
        .addKeyValue("project", key.project())
        .addKeyValue("env", key.env())
        .addKeyValue("seq", snapshot.seq())
        .log("snapshot loaded");
    return snapshot;
  }

  /** False until the first successful load. */
  boolean isLoaded() {
    return loaded;
  }

  Optional<Snapshot> get(String project, String env) {
    return Optional.ofNullable(snapshots.get(new Key(project, env)));
  }
}
