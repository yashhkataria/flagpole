package io.github.yashhkataria.flagpole.server.sdkapi;

import io.github.yashhkataria.flagpole.server.store.ChangeLogged;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Handles "this environment changed" signals one at a time on its own thread. A signal for an
 * environment that is already waiting is merged into it, so at most one per environment is queued.
 */
final class Rings implements AutoCloseable {

  private static final Logger log = LoggerFactory.getLogger(Rings.class);

  private final Set<ChangeLogged> waiting = ConcurrentHashMap.newKeySet();
  private final ExecutorService worker;
  private final Consumer<ChangeLogged> handler;

  Rings(String threadName, Consumer<ChangeLogged> handler) {
    this.worker = Executors.newSingleThreadExecutor(Thread.ofVirtual().name(threadName).factory());
    this.handler = handler;
  }

  void add(ChangeLogged change) {
    if (!waiting.add(change)) {
      return;
    }
    try {
      worker.execute(
          () -> {
            waiting.remove(change); // before handling, so a later change is handled again
            try {
              handler.accept(change);
            } catch (RuntimeException e) {
              log.warn("could not handle a change of {}; the next poll will", change, e);
            }
          });
    } catch (RejectedExecutionException e) {
      // shutting down; the other replicas poll
    }
  }

  @Override
  public void close() {
    worker.shutdownNow();
  }
}
