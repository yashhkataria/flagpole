package io.github.yashhkataria.flagpole.sdk;

import io.github.yashhkataria.flagpole.core.eval.Evaluator;
import io.github.yashhkataria.flagpole.core.eval.PreparedFlag;
import io.github.yashhkataria.flagpole.core.model.EvalContext;
import io.github.yashhkataria.flagpole.core.model.EvaluationResult;
import io.github.yashhkataria.flagpole.core.model.FlagValue;
import io.github.yashhkataria.flagpole.core.model.FlagValue.BoolValue;
import io.github.yashhkataria.flagpole.core.model.FlagValue.StringValue;
import io.github.yashhkataria.flagpole.json.SdkFlag;
import io.github.yashhkataria.flagpole.json.SdkSnapshot;
import io.github.yashhkataria.flagpole.sdk.FlagChange.Kind;
import java.lang.System.Logger.Level;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Answers "which variation does this user get?" from memory, and keeps the flags up to date in the
 * background (design section 10). Create one per application and share it: it is thread-safe.
 *
 * <pre>{@code
 * FlagPoleClient flags = FlagPoleClient.builder()
 *     .baseUrl("http://localhost:8080").project("default").environment("dev").build();
 * boolean multiply = flags.boolVariation("calc-multiply",
 *     EvalContext.builder("user-42").attribute("platform", "android").build(), false);
 * }</pre>
 *
 * <p>Variation methods never throw and never wait for the network. If the server is down they use
 * the last flags downloaded, or the caller's default if there never were any.
 */
public final class FlagPoleClient implements AutoCloseable {

  private static final System.Logger log = System.getLogger(FlagPoleClient.class.getName());
  private static final Duration FIRST_RETRY = Duration.ofSeconds(1);
  private static final Duration MAX_RETRY = Duration.ofSeconds(30);

  /** A downloaded flag, and the same flag ready to evaluate. */
  private record Entry(SdkFlag source, PreparedFlag prepared) {}

  private final Duration pollInterval;
  private final Fetcher fetcher;
  private final Listeners listeners = new Listeners();
  private final ScheduledExecutorService poller =
      Executors.newSingleThreadScheduledExecutor(
          Thread.ofPlatform().name("flagpole-poller").daemon().factory());
  private final CountDownLatch firstDownload = new CountDownLatch(1);

  /** Never modified, only replaced; null until the first download. */
  private volatile Map<String, Entry> flags;

  private volatile boolean lastPollFailed;
  private volatile boolean startupWaitOver;
  private int failuresInARow; // poller thread only

  private FlagPoleClient(Builder b, URI uri) {
    this.pollInterval = b.pollInterval;
    this.fetcher = new Fetcher(uri, b.requestTimeout);
  }

  public static Builder builder() {
    return new Builder();
  }

  // --------------------------------------------------------------- evaluating

  /** The flag's value for this user, or {@code defaultValue} if there's no usable answer. */
  public boolean boolVariation(String flagKey, EvalContext context, boolean defaultValue) {
    EvaluationResult r = evaluate(flagKey, context, BoolValue.of(defaultValue));
    return r.value() instanceof BoolValue(boolean value) ? value : defaultValue;
  }

  /** Like {@link #boolVariation}, with the reason. */
  public EvaluationDetail<Boolean> boolVariationDetail(
      String flagKey, EvalContext context, boolean defaultValue) {
    EvaluationResult r = evaluate(flagKey, context, BoolValue.of(defaultValue));
    return detail(r, r.value() instanceof BoolValue(boolean value) ? value : defaultValue);
  }

  /** The flag's value for this user, or {@code defaultValue} (which may be null). */
  public String stringVariation(String flagKey, EvalContext context, String defaultValue) {
    return stringVariationDetail(flagKey, context, defaultValue).value();
  }

  /** Like {@link #stringVariation}, with the reason. */
  public EvaluationDetail<String> stringVariationDetail(
      String flagKey, EvalContext context, String defaultValue) {
    // The evaluator needs a string to know the type; a null default is put back below.
    EvaluationResult r =
        evaluate(flagKey, context, new StringValue(defaultValue == null ? "" : defaultValue));
    boolean served = !r.isDefault() && r.value() instanceof StringValue;
    return detail(r, served ? ((StringValue) r.value()).value() : defaultValue);
  }

  private EvaluationResult evaluate(String flagKey, EvalContext context, FlagValue defaultValue) {
    Map<String, Entry> current = flags;
    Entry entry = current == null ? null : current.get(flagKey);
    return Evaluator.evaluate(entry == null ? null : entry.prepared(), context, defaultValue);
  }

  private static <T> EvaluationDetail<T> detail(EvaluationResult r, T value) {
    return new EvaluationDetail<>(
        value, r.variationKey(), r.reason(), r.flagVersion(), r.configVersion());
  }

  // ------------------------------------------------------- state and listeners

  public ClientState state() {
    if (flags != null) {
      return lastPollFailed ? ClientState.STALE : ClientState.READY;
    }
    return startupWaitOver ? ClientState.FAILED : ClientState.INITIALIZING;
  }

  /**
   * Calls {@code listener} whenever this flag changes, after the change is in effect; not for the
   * first download. Listeners share one background thread, so a slow one delays the others (but
   * never the flags).
   */
  public void onFlagChange(String flagKey, Consumer<FlagChange> listener) {
    listeners.add(
        Objects.requireNonNull(flagKey, "flagKey"), Objects.requireNonNull(listener, "listener"));
  }

  /** Stops updating. Variation methods keep answering from the last flags. */
  @Override
  public void close() {
    poller.shutdownNow();
    fetcher.close();
    listeners.close();
  }

  // ------------------------------------------------------------------ polling

  private void start(Duration initTimeout) {
    poller.execute(this::pollAndReschedule);
    try {
      if (!firstDownload.await(initTimeout.toNanos(), TimeUnit.NANOSECONDS)) {
        log.log(
            Level.WARNING,
            "no flags after {0}; using the defaults in your code, and still trying",
            initTimeout);
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt(); // the app is stopping; let it see that
    }
    startupWaitOver = true;
  }

  private void pollAndReschedule() {
    try {
      poll();
    } catch (InterruptedException e) {
      return; // closed
    } finally {
      if (!poller.isShutdown()) {
        try {
          poller.schedule(this::pollAndReschedule, nextDelay().toNanos(), TimeUnit.NANOSECONDS);
        } catch (RejectedExecutionException e) {
          // closed in the meantime
        }
      }
    }
  }

  private void poll() throws InterruptedException {
    try {
      fetcher.fetch().ifPresent(this::apply);
      if (lastPollFailed) {
        log.log(Level.INFO, "connected to the FlagPole server again");
      }
      failuresInARow = 0;
      lastPollFailed = false;
      firstDownload.countDown();
    } catch (Exception | StackOverflowError | OutOfMemoryError e) {
      if (e instanceof InterruptedException interrupted) {
        throw interrupted;
      }
      if (!lastPollFailed && !poller.isShutdown()) { // once per outage, not once per attempt
        log.log(Level.WARNING, "can''t update flags, still trying: {0}", e.toString());
      }
      failuresInARow++;
      lastPollFailed = true;
    }
  }

  /**
   * Slightly random, so that many apps started together don't all call at the same moment. After a
   * failure: 1 s, 2 s, 4 s ... up to 30 s, but never slower than the normal interval.
   */
  private Duration nextDelay() {
    Duration delay = pollInterval;
    double least = 0.9;
    if (failuresInARow > 0) {
      Duration backoff = FIRST_RETRY.multipliedBy(1L << Math.min(failuresInARow - 1, 5));
      backoff = backoff.compareTo(MAX_RETRY) < 0 ? backoff : MAX_RETRY;
      delay = backoff.compareTo(pollInterval) < 0 ? backoff : pollInterval;
      least = 0.5;
    }
    return Duration.ofNanos(
        (long) (delay.toNanos() * ThreadLocalRandom.current().nextDouble(least, 1.0)));
  }

  /** Swaps in a whole new set of flags, then reports what is different. */
  private void apply(SdkSnapshot snapshot) {
    Map<String, Entry> before = flags;
    Map<String, Entry> after = HashMap.newHashMap(snapshot.flags().size());
    for (SdkFlag f : snapshot.flags()) {
      String key = f.flag().key();
      Entry old = before == null ? null : before.get(key);
      after.put(key, old != null && old.source().equals(f) ? old : prepare(f));
    }
    flags = after;
    if (before == null) {
      return;
    }
    after.forEach(
        (key, entry) -> {
          Entry old = before.get(key);
          if (old != entry) {
            listeners.notify(
                new FlagChange(
                    key,
                    old == null ? Kind.CREATED : Kind.UPDATED,
                    entry.prepared().flagVersion(),
                    entry.prepared().configVersion()));
          }
        });
    for (String key : before.keySet()) {
      if (!after.containsKey(key)) {
        listeners.notify(new FlagChange(key, Kind.REMOVED, 0, 0));
      }
    }
  }

  private static Entry prepare(SdkFlag f) {
    PreparedFlag prepared =
        f.problems().isEmpty()
            ? PreparedFlag.prepare(f.flag(), f.config())
            : PreparedFlag.unusable(f.flag(), f.config(), f.problems());
    if (prepared.isMalformed()) {
      log.log(
          Level.WARNING,
          "can''t use flag {0}, its callers get their defaults (is this SDK too old?): {1}",
          f.flag().key(),
          prepared.errors());
    }
    return new Entry(f, prepared);
  }

  // ----------------------------------------------------------------- building

  /**
   * Settings of a client. {@code baseUrl}, {@code project} and {@code environment} are required.
   */
  public static final class Builder {

    private static final Duration MIN_POLL_INTERVAL = Duration.ofMillis(100);
    private static final Duration MAX_DURATION = Duration.ofDays(1);

    private String baseUrl;
    private String project;
    private String environment;
    private Duration initTimeout = Duration.ofSeconds(5);
    private Duration pollInterval = Duration.ofSeconds(60);
    private Duration requestTimeout = Duration.ofSeconds(10);

    private Builder() {}

    /** The FlagPole server, e.g. {@code http://localhost:8080}. */
    public Builder baseUrl(String v) {
      this.baseUrl = v;
      return this;
    }

    public Builder project(String v) {
      this.project = v;
      return this;
    }

    public Builder environment(String v) {
      this.environment = v;
      return this;
    }

    /** How long {@link #build} waits for the first flags. Default 5 s; zero doesn't wait. */
    public Builder initTimeout(Duration v) {
      this.initTimeout = v;
      return this;
    }

    /** How often to check for changes. Default 60 s, at least 100 ms. */
    public Builder pollInterval(Duration v) {
      this.pollInterval = v;
      return this;
    }

    /** The limit on one complete download. Default 10 s. */
    public Builder requestTimeout(Duration v) {
      this.requestTimeout = v;
      return this;
    }

    /**
     * Starts the client and waits up to {@code initTimeout} for the first flags. A server that is
     * down is not an error: the client is returned anyway and keeps trying.
     *
     * @throws IllegalArgumentException if a setting is missing or makes no sense
     */
    public FlagPoleClient build() {
      require(baseUrl != null && !baseUrl.isBlank(), "baseUrl is required");
      require(project != null && !project.isBlank(), "project is required");
      require(environment != null && !environment.isBlank(), "environment is required");
      requireBetween("initTimeout", initTimeout, Duration.ZERO);
      requireBetween("pollInterval", pollInterval, MIN_POLL_INTERVAL);
      requireBetween("requestTimeout", requestTimeout, Duration.ofMillis(1));
      URI uri =
          URI.create(
              baseUrl.strip().replaceAll("/+$", "")
                  + "/sdk/v1/projects/"
                  + encode(project)
                  + "/environments/"
                  + encode(environment)
                  + "/flags");
      require(
          ("http".equals(uri.getScheme()) || "https".equals(uri.getScheme()))
              && uri.getHost() != null,
          "baseUrl must look like http://host:port, got " + baseUrl);
      FlagPoleClient client = new FlagPoleClient(this, uri);
      client.start(initTimeout);
      return client;
    }

    private static String encode(String segment) {
      return URLEncoder.encode(segment, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static void requireBetween(String name, Duration value, Duration least) {
      require(
          value != null && value.compareTo(least) >= 0 && value.compareTo(MAX_DURATION) <= 0,
          name + " must be between " + least + " and " + MAX_DURATION + ", got " + value);
    }

    private static void require(boolean ok, String message) {
      if (!ok) {
        throw new IllegalArgumentException(message);
      }
    }
  }
}
