package io.github.yashhkataria.flagpole.sdk;

import io.github.yashhkataria.flagpole.core.eval.Evaluator;
import io.github.yashhkataria.flagpole.core.eval.PreparedFlag;
import io.github.yashhkataria.flagpole.core.model.EvalContext;
import io.github.yashhkataria.flagpole.core.model.EvaluationResult;
import io.github.yashhkataria.flagpole.core.model.FlagValue;
import io.github.yashhkataria.flagpole.core.model.FlagValue.BoolValue;
import io.github.yashhkataria.flagpole.core.model.FlagValue.StringValue;
import io.github.yashhkataria.flagpole.json.FlagJson;
import io.github.yashhkataria.flagpole.json.SdkFlag;
import io.github.yashhkataria.flagpole.json.SdkSnapshot;
import io.github.yashhkataria.flagpole.sdk.FlagChange.Kind;
import java.io.IOException;
import java.lang.System.Logger.Level;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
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
  private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(3);
  private static final Duration FIRST_RETRY = Duration.ofSeconds(1);
  private static final Duration MAX_RETRY = Duration.ofSeconds(30);

  /** A stream that ended sooner than this didn't really work, so the next try waits longer. */
  private static final Duration SHORT_STREAM = Duration.ofSeconds(10);

  /** A downloaded flag, and the same flag ready to evaluate. */
  private record Entry(SdkFlag source, PreparedFlag prepared) {}

  private final boolean streaming;
  private final Duration pollInterval;
  private final Duration requestTimeout;
  private final Duration maxSilence;
  private final HttpClient http =
      HttpClient.newBuilder()
          .version(HttpClient.Version.HTTP_1_1)
          .connectTimeout(CONNECT_TIMEOUT)
          .build();
  private final URI streamUri;
  private final Fetcher fetcher;
  private final Listeners listeners = new Listeners();
  private final Thread updater =
      Thread.ofPlatform().name("flagpole-updater").daemon().unstarted(this::update);
  private final CountDownLatch firstDownload = new CountDownLatch(1);

  /** Never modified, only replaced; null until the first download. */
  private volatile Map<String, Entry> flags;

  private volatile boolean lastContactFailed;
  private volatile boolean startupWaitOver;
  private volatile boolean closed;

  // Used by the updater thread only.
  private Position position; // of `flags`; null if unknown
  private boolean needsFullCopy; // something was missed, so continuing from `position` won't do
  private int failuresInARow; // calls that didn't work at all
  private int shortStreamsInARow; // streams that did, but not for long
  private boolean streamFailed;

  private FlagPoleClient(Builder b, String environmentUri) {
    this.streaming = b.streaming;
    this.pollInterval = b.pollInterval;
    this.requestTimeout = b.requestTimeout;
    this.maxSilence = b.maxSilence;
    this.streamUri = URI.create(environmentUri + "/stream");
    this.fetcher = new Fetcher(http, URI.create(environmentUri + "/flags"), b.requestTimeout);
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
      return lastContactFailed ? ClientState.STALE : ClientState.READY;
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
    closed = true;
    updater.interrupt();
    http.shutdownNow();
    listeners.close();
  }

  // ----------------------------------------------------------------- updating

  private void start(Duration initTimeout) {
    updater.start();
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

  /**
   * The updater thread: listens to the stream, and asks for the flags whenever there is no stream.
   * Nothing that goes wrong may end it before {@link #close}.
   */
  private void update() {
    while (!closed) {
      try {
        if (streaming && stream()) {
          // It worked and ended: a restart, or simply its age. All apps come back at once, so
          // spread them over a second.
          sleep(FIRST_RETRY, 0);
        } else {
          poll();
          sleep(nextDelay(), streaming || failuresInARow > 0 ? 0.5 : 0.9);
        }
      } catch (InterruptedException e) {
        return; // closed
      } catch (RuntimeException | StackOverflowError | OutOfMemoryError e) {
        log.log(Level.WARNING, "unexpected problem while updating flags, still trying", e);
        failuresInARow++;
      }
    }
  }

  /** Follows a stream until it ends. Returns true if it worked for a while. */
  private boolean stream() throws InterruptedException {
    long start = 0;
    try (EventStream events =
        EventStream.open(
            http,
            streamUri,
            position == null || needsFullCopy ? null : position.toString(),
            requestTimeout,
            maxSilence)) {
      start = System.nanoTime();
      failuresInARow = 0; // an earlier outage is over and must not slow down the next reconnect
      if (streamFailed) {
        log.log(Level.INFO, "receiving flag changes in real time again");
        streamFailed = false;
      }
      if (flags != null) {
        contactWorked(); // up to date: the server first sends what this client missed, if anything
      }
      for (EventStream.Event e; (e = events.next()) != null; ) {
        handle(e);
        contactWorked();
      }
    } catch (Exception | StackOverflowError | OutOfMemoryError e) {
      if (closed || e instanceof InterruptedException) {
        throw new InterruptedException();
      }
      if (!(e instanceof IOException)) {
        needsFullCopy = true; // an event we couldn't use; `position` still says what is older
      }
      if (!streamFailed) { // once per outage
        log.log(Level.INFO, "no real-time changes for now, checking regularly: {0}", e.toString());
        streamFailed = true;
      }
    }
    if (closed) {
      throw new InterruptedException();
    }
    if (start == 0) {
      failuresInARow++;
      return false;
    }
    boolean worked = System.nanoTime() - start > SHORT_STREAM.toNanos();
    shortStreamsInARow = worked ? 0 : shortStreamsInARow + 1;
    return worked;
  }

  private void handle(EventStream.Event event) {
    if (event.name().equals("put")) {
      apply(FlagJson.readSnapshot(event.data().getBytes(StandardCharsets.UTF_8)));
      return;
    }
    Position next = Position.parse(event.id());
    if (next == null) {
      return; // not a change of flags: something a newer server also sends
    }
    if (position == null || !position.db().equals(next.db()) || next.seq() > position.seq() + 1) {
      throw new IllegalStateException("missed changes between " + position + " and " + next);
    }
    if (next.seq() <= position.seq()) {
      return; // already have it
    }
    Map<String, Entry> after = new HashMap<>(flags);
    switch (event.name()) {
      case "patch" -> {
        SdkFlag flag = FlagJson.readSdkFlag(event.data());
        after.put(flag.flag().key(), prepare(flag));
      }
      case "delete" -> after.remove(FlagJson.readDeletedKey(event.data()));
      default -> throw new IllegalStateException("unknown kind of change: " + event.name());
    }
    swap(after);
    position = next;
  }

  private void poll() throws InterruptedException {
    try {
      Optional<SdkSnapshot> news = fetcher.fetch();
      // With several servers, this one may not have heard yet of a change another one sent us.
      news.filter(s -> !isOlder(s)).ifPresent(this::apply);
      if (!streaming) {
        failuresInARow = 0; // with streaming, they count the failed streams
      }
      contactWorked();
    } catch (Exception | StackOverflowError | OutOfMemoryError e) {
      if (closed || e instanceof InterruptedException) {
        throw new InterruptedException();
      }
      if (!lastContactFailed) { // once per outage, not once per attempt
        log.log(Level.WARNING, "can''t update flags, still trying: {0}", e.toString());
      }
      if (!streaming) {
        failuresInARow++;
      }
      lastContactFailed = true;
    }
  }

  private boolean isOlder(SdkSnapshot s) {
    return position != null && position.db().equals(s.db()) && s.seq() < position.seq();
  }

  private void contactWorked() {
    if (lastContactFailed) {
      log.log(Level.INFO, "connected to the FlagPole server again");
    }
    lastContactFailed = false;
    if (flags != null) {
      firstDownload.countDown();
    }
  }

  /** 1 s, 2 s, 4 s ... up to 30 s after failures, but never slower than the normal interval. */
  private Duration nextDelay() {
    int failures = Math.max(failuresInARow, shortStreamsInARow);
    if (failures == 0) {
      return pollInterval;
    }
    Duration backoff = FIRST_RETRY.multipliedBy(1L << Math.min(failures - 1, 5));
    return Collections.min(List.of(backoff, MAX_RETRY, pollInterval));
  }

  /** Slightly random, so that many apps don't all call at the same moment. */
  private static void sleep(Duration most, double least) throws InterruptedException {
    double part = ThreadLocalRandom.current().nextDouble(least, 1.0);
    Thread.sleep(Duration.ofNanos((long) (most.toNanos() * part)));
  }

  /** Takes over a full copy. */
  private void apply(SdkSnapshot snapshot) {
    Map<String, Entry> before = flags;
    Map<String, Entry> after = HashMap.newHashMap(snapshot.flags().size());
    for (SdkFlag f : snapshot.flags()) {
      String key = f.flag().key();
      Entry old = before == null ? null : before.get(key);
      after.put(key, old != null && old.source().equals(f) ? old : prepare(f));
    }
    swap(after);
    position = snapshot.db() == null ? null : new Position(snapshot.db(), snapshot.seq());
    needsFullCopy = false;
  }

  /** Swaps in a whole new set of flags, then reports what is different. */
  private void swap(Map<String, Entry> after) {
    Map<String, Entry> before = flags;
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
    private Duration maxSilence = Duration.ofSeconds(45); // three missed signs of life
    private boolean streaming = true;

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

    /**
     * Whether the server sends changes as they happen (default), or the client only checks every
     * {@link #pollInterval}. If a network doesn't let streams through, the client notices and
     * checks regularly by itself.
     */
    public Builder streaming(boolean v) {
      this.streaming = v;
      return this;
    }

    /** For tests: how long the stream may be silent before it counts as dead. */
    Builder maxSilence(Duration v) {
      this.maxSilence = v;
      return this;
    }

    /**
     * How often to check for changes while there is no stream; at least every 30 s if there should
     * be one. Default 60 s, at least 100 ms.
     */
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
      String environmentUri =
          baseUrl.strip().replaceAll("/+$", "")
              + "/sdk/v1/projects/"
              + encode(project)
              + "/environments/"
              + encode(environment);
      URI uri = URI.create(environmentUri);
      require(
          ("http".equals(uri.getScheme()) || "https".equals(uri.getScheme()))
              && uri.getHost() != null,
          "baseUrl must look like http://host:port, got " + baseUrl);
      FlagPoleClient client = new FlagPoleClient(this, environmentUri);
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
