package io.github.yashhkataria.flagpole.server.sdkapi;

import io.github.yashhkataria.flagpole.server.store.ChangeLogged;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Refreshes an environment's snapshot right after a commit, instead of at the next poll.
 *
 * <p>The refresh runs on a thread of its own: the committing request still holds its database
 * connection here, and enough of them waiting for a refresh would leave it none to work with.
 */
@Component
class SnapshotDoorbell {

  private final Rings refreshes;

  SnapshotDoorbell(Snapshots snapshots) {
    this.refreshes = new Rings("snapshot-doorbell", c -> snapshots.refresh(c.project(), c.env()));
  }

  @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
  void ring(ChangeLogged change) {
    refreshes.add(change);
  }

  @PreDestroy
  void stop() {
    refreshes.close();
  }
}
