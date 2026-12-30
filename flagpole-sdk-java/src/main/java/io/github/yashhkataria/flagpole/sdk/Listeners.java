package io.github.yashhkataria.flagpole.sdk;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * The app's change listeners. They run one at a time, in order, on a thread of their own: a
 * listener that hangs or throws must not stop flags (and kill switches) from updating.
 */
final class Listeners implements AutoCloseable {

  private static final System.Logger log = System.getLogger(FlagPoleClient.class.getName());
  private static final int MAX_WAITING = 1_000;

  private final Map<String, List<Consumer<FlagChange>>> byFlag = new ConcurrentHashMap<>();
  private final ThreadPoolExecutor executor =
      new ThreadPoolExecutor(
          1,
          1,
          0,
          TimeUnit.SECONDS,
          new ArrayBlockingQueue<>(MAX_WAITING),
          Thread.ofPlatform().name("flagpole-listeners").daemon().factory());

  void add(String flagKey, Consumer<FlagChange> listener) {
    byFlag.computeIfAbsent(flagKey, k -> new CopyOnWriteArrayList<>()).add(listener);
  }

  void notify(FlagChange change) {
    for (Consumer<FlagChange> listener : byFlag.getOrDefault(change.flagKey(), List.of())) {
      try {
        executor.execute(() -> run(listener, change));
      } catch (RejectedExecutionException e) {
        if (!executor.isShutdown()) {
          log.log(
              System.Logger.Level.WARNING,
              "dropped {0}: {1} notifications are waiting for slow flag listeners",
              change,
              MAX_WAITING);
        }
      }
    }
  }

  private static void run(Consumer<FlagChange> listener, FlagChange change) {
    try {
      listener.accept(change);
    } catch (Throwable t) { // app code: whatever it throws, the next listener still runs
      log.log(System.Logger.Level.WARNING, "a flag listener failed on " + change, t);
    }
  }

  @Override
  public void close() {
    executor.shutdownNow();
  }
}
