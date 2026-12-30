package io.github.yashhkataria.flagpole.server.sdkapi;

import io.github.yashhkataria.flagpole.server.store.ChangeLogged;
import jakarta.annotation.PreDestroy;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Refreshes the snapshots right after a commit, instead of at the next poll.
 *
 * <p>The refresh runs on a thread of its own: the committing request still holds its database
 * connection here, and enough of them waiting for a refresh would leave it none to work with. Rings
 * while a refresh is waiting to start are merged into it, so at most one is ever queued.
 */
@Component
class SnapshotDoorbell {

  private final Snapshots snapshots;
  private final AtomicBoolean queued = new AtomicBoolean();
  private final ExecutorService worker =
      Executors.newSingleThreadExecutor(Thread.ofVirtual().name("snapshot-doorbell").factory());

  SnapshotDoorbell(Snapshots snapshots) {
    this.snapshots = snapshots;
  }

  @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
  void ring(ChangeLogged change) {
    if (queued.compareAndSet(false, true)) {
      worker.execute(
          () -> {
            queued.set(false); // before reading, so a later commit queues another refresh
            snapshots.poll();
          });
    }
  }

  @PreDestroy
  void stop() {
    worker.shutdownNow();
  }
}
