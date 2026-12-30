package io.github.yashhkataria.flagpole.server.store;

import io.github.yashhkataria.flagpole.server.FlagPoleProperties;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Deletes old change events. Every replica runs it; deleting twice is harmless. Small batches keep
 * each statement short.
 */
@Component
class EventCleanup {

  private static final Logger log = LoggerFactory.getLogger(EventCleanup.class);
  private static final int BATCH = 1_000;
  private static final int MAX_BATCHES = 50;

  private final ChangeEvents events;
  private final Duration retention;

  EventCleanup(ChangeEvents events, FlagPoleProperties properties) {
    this.events = events;
    this.retention = properties.events().retention();
  }

  @Scheduled(initialDelayString = "1m", fixedDelayString = "${flagpole.events.cleanup-interval}")
  void run() {
    try {
      int total = 0;
      for (int i = 0; i < MAX_BATCHES; i++) {
        int deleted = events.deleteOlderThan(retention, BATCH);
        total += deleted;
        if (deleted < BATCH) {
          break;
        }
      }
      if (total > 0) {
        log.atInfo().addKeyValue("deleted", total).log("old change events deleted");
      }
    } catch (DataAccessException e) {
      log.warn("could not delete old change events; will try again", e);
    }
  }
}
