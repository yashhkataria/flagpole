package io.github.yashhkataria.flagpole.sdk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.yashhkataria.flagpole.core.model.ErrorKind;
import io.github.yashhkataria.flagpole.core.model.EvalContext;
import io.github.yashhkataria.flagpole.core.model.Reason;
import io.github.yashhkataria.flagpole.sdk.FakeServer.Mode;
import io.github.yashhkataria.flagpole.sdk.FlagChange.Kind;
import io.github.yashhkataria.flagpole.sdk.FlagPoleClient.Builder;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

@Timeout(20)
class FlagPoleClientTest {

  private static final EvalContext USER =
      EvalContext.builder("u1").attribute("platform", "ios").build();

  // --------------------------------------------------------------- happy path

  @Test
  void answersFromTheDownloadedFlags() throws IOException {
    try (var server = new FakeServer(bool("multiply", 3, true), string("theme", 1, "dark"));
        var client = client(server)) {
      assertThat(client.state()).isEqualTo(ClientState.READY);
      assertThat(server.path).isEqualTo("/sdk/v1/projects/my%20shop/environments/dev/flags");
      assertThat(client.boolVariation("multiply", USER, false)).isTrue();
      assertThat(client.stringVariation("theme", USER, "light")).isEqualTo("dark");
      assertThat(client.boolVariationDetail("multiply", USER, false))
          .isEqualTo(new EvaluationDetail<>(true, "on", Reason.FALLTHROUGH, 1, 3));
    }
  }

  @Test
  void picksUpChangesAndAsksOnlyForNews() throws IOException {
    try (var server = new FakeServer(bool("multiply", 1, false));
        var client = client(server)) {
      await(() -> server.notModified.get() >= 2);
      assertThat(client.state()).isEqualTo(ClientState.READY);
      server.flags(bool("multiply", 2, true));
      await(() -> client.boolVariation("multiply", USER, false));
    }
  }

  // ------------------------------------------------------------ when it's down

  @Test
  void usesDefaultsUntilAServerThatWasDownComesUp() throws IOException {
    int port;
    try (var server = new FakeServer()) {
      port = server.port();
    }
    List<FlagChange> changes = new CopyOnWriteArrayList<>();
    try (var client = client(port, b -> b.initTimeout(Duration.ofMillis(200)))) {
      client.onFlagChange("multiply", changes::add);
      assertThat(client.state()).isEqualTo(ClientState.FAILED);
      assertThat(client.boolVariation("multiply", USER, true)).isTrue();
      assertThat(client.stringVariation("theme", USER, "light")).isEqualTo("light");
      assertThat(client.boolVariationDetail("multiply", USER, true).reason())
          .isEqualTo(Reason.FLAG_NOT_FOUND);
      try (var server = new FakeServer(port, bool("multiply", 1, false))) {
        await(() -> client.state() == ClientState.READY);
        assertThat(server.requests).hasPositiveValue();
        assertThat(client.boolVariation("multiply", USER, true)).isFalse();
      }
      assertThat(changes).as("the first download isn't a change").isEmpty();
    }
  }

  @ParameterizedTest
  @EnumSource(mode = EnumSource.Mode.EXCLUDE, names = "OK")
  void keepsTheLastFlagsWhenTheServerMisbehaves(Mode mode) throws IOException {
    try (var server = new FakeServer(bool("multiply", 1, true));
        var client = client(server)) {
      server.mode = mode;
      await(() -> client.state() == ClientState.STALE);
      assertThat(client.boolVariation("multiply", USER, false)).isTrue();

      server.flags(bool("multiply", 2, false));
      server.mode = Mode.OK;
      await(() -> client.state() == ClientState.READY);
      assertThat(client.boolVariation("multiply", USER, true)).isFalse();
    }
  }

  @Test
  void startsWithinItsLimitWhenTheServerHangs() throws IOException {
    try (var server = new FakeServer()) {
      server.mode = Mode.HANGS_MID_BODY;
      long start = System.nanoTime();
      try (var client = client(server, b -> b.initTimeout(Duration.ofMillis(300)))) {
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(2));
        assertThat(client.state()).isEqualTo(ClientState.FAILED);
      }
    }
  }

  @Test
  void anInterruptedStartReturnsAndKeepsTheInterrupt() throws IOException {
    try (var server = new FakeServer()) {
      server.mode = Mode.ERROR_500;
      Thread.currentThread().interrupt();
      try (var client = client(server)) {
        assertThat(Thread.interrupted()).isTrue();
        assertThat(client.boolVariation("multiply", USER, true)).isTrue();
      }
    }
  }

  @Test
  void closeStopsPollingButKeepsAnswering() throws IOException {
    try (var server = new FakeServer(bool("multiply", 1, true))) {
      var client = client(server);
      client.close();
      client.close();
      LockSupport.parkNanos(Duration.ofMillis(150).toNanos()); // a call already on its way
      int before = server.requests.get();
      LockSupport.parkNanos(Duration.ofMillis(400).toNanos());
      assertThat(server.requests.get()).isEqualTo(before);
      assertThat(client.boolVariation("multiply", USER, false)).isTrue();
    }
  }

  // ----------------------------------------------------------- never throws

  @Test
  void aFlagFromANewerServerOnlyAffectsItself() throws IOException {
    String newField = bool("aa", 1, true).replace("\"salt\"", "\"owner\":{\"team\":1},\"salt\"");
    String newOperator =
        bool("bb", 4, true)
            .replace(
                "\"rules\":[]",
                "\"rules\":[{\"id\":\"r1\",\"conditions\":[{\"attribute\":\"platform\","
                    + "\"operator\":\"soundsLike\",\"values\":[\"x\"]}],"
                    + "\"serve\":{\"variation\":\"on\"}}]");
    String newShape = bool("cc", 5, true).replace("{\"variation\":\"on\"}", "{\"schedule\":[]}");
    try (var server = new FakeServer(newField, newOperator, newShape, "7", "{\"key\":null}");
        var client = client(server)) {
      assertThat(client.boolVariation("aa", USER, false)).isTrue();
      for (String key : List.of("bb", "cc")) {
        assertThat(client.boolVariation(key, USER, false)).isFalse();
        assertThat(client.boolVariationDetail(key, USER, true).reason())
            .isEqualTo(new Reason.Error(ErrorKind.MALFORMED_FLAG));
      }
    }
  }

  @Test
  void oddArgumentsGiveTheDefault() throws IOException {
    try (var server = new FakeServer(bool("multiply", 1, true), string("theme", 1, "dark"));
        var client = client(server)) {
      assertThat(client.boolVariation(null, USER, true)).isTrue();
      assertThat(client.boolVariation("multiply", null, false)).isTrue();
      assertThat(client.stringVariation("theme", null, null)).isEqualTo("dark");
      assertThat(client.stringVariation("nope", USER, null)).isNull();
      assertThat(client.stringVariation("multiply", USER, null)).isNull();
      assertThat(client.boolVariationDetail("theme", USER, true))
          .isEqualTo(
              new EvaluationDetail<>(true, null, new Reason.Error(ErrorKind.WRONG_TYPE), 1, 1));
    }
  }

  // ----------------------------------------------------------------- privacy

  /**
   * The promise to app owners (design section 10): who their users are never leaves their app. If
   * this fails, the SDK has started to send something new; don't just add it to the list.
   */
  @Test
  void nothingAboutUsersIsEverSent() throws IOException {
    String secret = "s3cret";
    EvalContext user =
        EvalContext.builder("user-" + secret)
            .attribute("city", "city-" + secret)
            .attribute("name-" + secret, 424242)
            .attribute("home", 12.345678, 98.765432)
            .build();
    String rule =
        "\"rules\":[{\"id\":\"r1\",\"conditions\":[{\"attribute\":\"city\",\"operator\":\"in\","
            + "\"values\":[\"Delhi\"]}],\"serve\":{\"variation\":\"on\"}}]";
    try (var server =
            new FakeServer(bool("multiply", 1, false).replace("\"rules\":[]", rule), "7");
        var client = client(server)) {
      client.onFlagChange("multiply", c -> client.boolVariation("multiply", user, false));
      for (Mode mode : List.of(Mode.OK, Mode.ERROR_500, Mode.NOT_JSON, Mode.OK)) {
        server.mode = mode;
        int before = server.requests.get();
        await(
            () -> {
              client.boolVariation("multiply", user, false);
              client.boolVariationDetail("nope", user, false);
              client.stringVariationDetail("multiply", user, "x");
              return server.requests.get() >= before + 2;
            });
      }
      server.flags(bool("multiply", 2, true));
      await(() -> client.boolVariation("multiply", user, false));

      assertThat(server.received)
          .hasSizeGreaterThan(8)
          .allMatch(r -> r.startsWith("GET /sdk/v1/projects/my%20shop/environments/dev/flags "))
          .noneMatch(r -> r.contains(secret) || r.contains("424242") || r.contains("345678"));
      assertThat(server.headerNames)
          .isSubsetOf(
              "Accept", "If-none-match", "Host", "User-agent", "Connection", "Content-length");
    }
  }

  // --------------------------------------------------------------- listeners

  @Test
  void listenersHearEachChangeOnce() throws IOException {
    try (var server = new FakeServer(bool("multiply", 1, false), bool("other", 1, false));
        var client = client(server)) {
      List<FlagChange> changes = new CopyOnWriteArrayList<>();
      List<Boolean> seen = new CopyOnWriteArrayList<>();
      client.onFlagChange("multiply", changes::add);
      client.onFlagChange("multiply", c -> seen.add(client.boolVariation("multiply", USER, false)));

      server.flags(bool("multiply", 2, true), bool("other", 1, false));
      await(() -> seen.size() == 1);
      int polls = server.notModified.get();
      await(() -> server.notModified.get() >= polls + 2); // unchanged: silence
      server.flags(bool("multiply", 2, true), bool("other", 2, true)); // another flag: silence
      await(() -> client.boolVariation("other", USER, false));
      server.flags(bool("other", 2, true));
      await(() -> seen.size() == 2);
      server.flags(bool("multiply", 9, true), bool("other", 2, true));
      await(() -> seen.size() == 3);

      assertThat(changes)
          .containsExactly(
              new FlagChange("multiply", Kind.UPDATED, 1, 2),
              new FlagChange("multiply", Kind.REMOVED, 0, 0),
              new FlagChange("multiply", Kind.CREATED, 1, 9));
      assertThat(seen).as("the change is in effect first").containsExactly(true, false, true);
    }
  }

  @Test
  void aListenerThatThrowsOrHangsDoesNotStopUpdates() throws IOException {
    try (var server = new FakeServer(bool("multiply", 1, false));
        var client = client(server)) {
      var reached = new CountDownLatch(1);
      client.onFlagChange(
          "multiply",
          c -> {
            throw new AssertionError("broken listener");
          });
      client.onFlagChange(
          "multiply",
          c -> {
            reached.countDown();
            LockSupport.parkNanos(Duration.ofMinutes(1).toNanos());
          });
      server.flags(bool("multiply", 2, true));
      await(() -> reached.getCount() == 0);
      server.flags(bool("multiply", 3, false)); // the kill switch, while a listener hangs
      await(() -> !client.boolVariation("multiply", USER, true));
      assertThat(client.state()).isEqualTo(ClientState.READY);
    }
  }

  // ----------------------------------------------------------------- settings

  static List<UnaryOperator<Builder>> badSettings() {
    return List.of(
        b -> b.baseUrl(null),
        b -> b.baseUrl("localhost:8080"),
        b -> b.baseUrl("ftp://localhost"),
        b -> b.project(" "),
        b -> b.environment(null),
        b -> b.pollInterval(Duration.ofMillis(5)),
        b -> b.pollInterval(Duration.ofDays(200_000)),
        b -> b.initTimeout(Duration.ofSeconds(-1)),
        b -> b.requestTimeout(null));
  }

  @ParameterizedTest
  @MethodSource("badSettings")
  void missingOrImpossibleSettingsAreRefused(UnaryOperator<Builder> change) {
    Builder b =
        FlagPoleClient.builder().baseUrl("http://localhost:1").project("p1").environment("dev");
    assertThatThrownBy(() -> change.apply(b).build()).isInstanceOf(IllegalArgumentException.class);
  }

  // ------------------------------------------------------------------ helpers

  private static FlagPoleClient client(FakeServer server) {
    return client(server, b -> b);
  }

  private static FlagPoleClient client(FakeServer server, UnaryOperator<Builder> settings) {
    return client(server.port(), settings);
  }

  private static FlagPoleClient client(int port, UnaryOperator<Builder> settings) {
    return settings
        .apply(
            FlagPoleClient.builder()
                .baseUrl("http://127.0.0.1:" + port + "/")
                .project("my shop")
                .environment("dev")
                .streaming(false) // see StreamingTest
                .pollInterval(Duration.ofMillis(100))
                .requestTimeout(Duration.ofMillis(500)))
        .build();
  }

  private static String bool(String key, int configVersion, boolean on) {
    return flag(
        key,
        "boolean",
        "[{\"key\":\"off\",\"value\":false},{\"key\":\"on\",\"value\":true}]",
        configVersion,
        on ? "on" : "off");
  }

  private static String string(String key, int configVersion, String serves) {
    return flag(
        key,
        "string",
        "[{\"key\":\"off\",\"value\":\"light\"},{\"key\":\""
            + serves
            + "\",\"value\":\""
            + serves
            + "\"}]",
        configVersion,
        serves);
  }

  private static String flag(
      String key, String type, String variations, int configVersion, String serves) {
    return "{\"key\":\"%s\",\"type\":\"%s\",\"variations\":%s,\"salt\":\"s\",\"version\":1,\"configVersion\":%d,\"config\":{\"enabled\":true,\"offVariation\":\"off\",\"targets\":{},\"rules\":[],\"fallthrough\":{\"variation\":\"%s\"}}}"
        .formatted(key, type, variations, configVersion, serves);
  }

  private static void await(BooleanSupplier condition) {
    long deadline = System.nanoTime() + Duration.ofSeconds(8).toNanos();
    while (!condition.getAsBoolean()) {
      assertThat(System.nanoTime()).as("gave up waiting").isLessThan(deadline);
      LockSupport.parkNanos(Duration.ofMillis(5).toNanos());
    }
  }
}
