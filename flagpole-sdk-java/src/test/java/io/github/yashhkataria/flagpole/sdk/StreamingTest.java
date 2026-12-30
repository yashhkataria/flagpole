package io.github.yashhkataria.flagpole.sdk;

import static io.github.yashhkataria.flagpole.sdk.FakeStreamServer.patch;
import static io.github.yashhkataria.flagpole.sdk.FakeStreamServer.put;
import static io.github.yashhkataria.flagpole.sdk.FakeStreamServer.snapshot;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.yashhkataria.flagpole.core.model.ErrorKind;
import io.github.yashhkataria.flagpole.core.model.EvalContext;
import io.github.yashhkataria.flagpole.core.model.Reason;
import io.github.yashhkataria.flagpole.sdk.FlagChange.Kind;
import io.github.yashhkataria.flagpole.sdk.FlagPoleClient.Builder;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;

@Timeout(20)
@Execution(ExecutionMode.CONCURRENT) // mostly waiting to reconnect; each has its own server
class StreamingTest {

  private static final EvalContext USER = EvalContext.builder("u1").build();

  private FakeStreamServer server;

  @BeforeEach
  void start() throws IOException {
    server = new FakeStreamServer();
    server.greeting = put("d1", 5, flag("aa", 1, false), flag("bb", 1, true));
  }

  @AfterEach
  void stop() {
    server.close();
  }

  @Test
  void changesArriveOneByOneWithoutAsking() {
    List<FlagChange> changes = new CopyOnWriteArrayList<>();
    try (var client = client()) {
      assertThat(client.state()).isEqualTo(ClientState.READY);
      assertThat(client.boolVariation("bb", USER, false)).isTrue();
      client.onFlagChange("aa", changes::add);
      client.onFlagChange("bb", changes::add);

      server.send(patch("d1", 6, flag("aa", 2, true)));
      await(() -> client.boolVariation("aa", USER, false));
      server.send("event: delete\nid: d1-7\ndata: {\"key\":\"bb\"}\n\n");
      await(() -> !client.boolVariation("bb", USER, false));
      await(() -> changes.size() == 2);
      assertThat(changes)
          .containsExactly(
              new FlagChange("aa", Kind.UPDATED, 1, 2), new FlagChange("bb", Kind.REMOVED, 0, 0));
      assertThat(server.polls).as("nothing had to be asked for").isZero();
    }
  }

  @Test
  void continuesWhereItStoppedAndIgnoresWhatItHas() {
    try (var client = client()) {
      server.send(patch("d1", 6, flag("aa", 2, true)));
      await(() -> client.boolVariation("aa", USER, false));
      server.greeting =
          patch("d1", 5, flag("aa", 1, false)) // repeats, which must not undo anything
              + patch("d1", 6, flag("aa", 1, false))
              + patch("d1", 7, flag("bb", 2, false));
      server.endStream();
      await(() -> !client.boolVariation("bb", USER, true));
      assertThat(server.positions).containsExactly("none", "d1-6");
      assertThat(client.boolVariation("aa", USER, false)).isTrue();
    }
  }

  @Test
  void aMissingChangeMeansAskingForEverythingAgain() {
    server.pollsWork = false; // so only the stream can repair it
    try (var client = client()) {
      server.greeting = put("d1", 8, flag("aa", 4, true));
      server.send(patch("d1", 8, flag("bb", 9, true))); // 6 and 7 never came
      await(() -> client.boolVariation("aa", USER, false));
      assertThat(server.positions).containsExactly("none", "none");
      assertThat(client.boolVariation("bb", USER, false)).as("gone in the full copy").isFalse();
    }
  }

  @Test
  void aNewDatabaseReplacesEverythingEvenWithLowerNumbers() {
    server.pollsWork = false;
    try (var client = client()) {
      server.send(put("d2", 1, flag("aa", 1, true)));
      await(() -> client.boolVariation("aa", USER, false));
      server.send(patch("d2", 2, flag("aa", 2, false)));
      await(() -> !client.boolVariation("aa", USER, true));
      server.send(patch("d1", 3, flag("aa", 3, true))); // of the old one
      await(() -> server.positions.size() == 2);
      assertThat(server.positions.getLast()).isEqualTo("none");
    }
  }

  @Test
  void aConnectionThatWentSilentIsReplaced() {
    try (var client = client(b -> b.maxSilence(Duration.ofMillis(300)))) {
      await(() -> server.positions.size() >= 2); // nothing was sent, and nothing failed either
      assertThat(server.positions).startsWith("none", "d1-5");
      assertThat(client.boolVariation("bb", USER, false)).isTrue();
    }
  }

  @Test
  void signsOfLifeKeepAQuietConnectionOpen() {
    // Longer than the limit in all, but with gaps far below it: a busy machine easily pauses for
    // half a second, and reconnecting would then be right.
    try (var client = client(b -> b.maxSilence(Duration.ofMillis(2_500)))) {
      for (int i = 0; i < 35; i++) {
        LockSupport.parkNanos(Duration.ofMillis(100).toNanos());
        server.send(": ping\n\n");
      }
      assertThat(server.positions).hasSize(1);
      assertThat(client.state()).isEqualTo(ClientState.READY);
    }
  }

  @Test
  void checksRegularlyWhileStreamsDontWorkAndReturnsToThem() {
    server.streamsWork = false; // a proxy that doesn't let them through, or a full server
    server.snapshot = snapshot("d1", 5, flag("aa", 1, false));
    try (var client = client(b -> b.pollInterval(Duration.ofMillis(100)))) {
      assertThat(client.state()).isEqualTo(ClientState.READY);
      server.snapshot = snapshot("d1", 6, flag("aa", 2, true));
      await(() -> client.boolVariation("aa", USER, false));
      server.streamsWork = true;
      server.greeting = patch("d1", 7, flag("aa", 3, false));
      await(() -> !client.boolVariation("aa", USER, true));
      assertThat(server.positions).containsExactly("d1-6");
    }
  }

  @Test
  void aServerThatIsBehindDoesNotTurnBackTime() {
    try (var client = client(b -> b.pollInterval(Duration.ofMillis(100)))) {
      server.send(patch("d1", 6, flag("aa", 2, true)));
      await(() -> client.boolVariation("aa", USER, false));
      server.snapshot = snapshot("d1", 5, flag("aa", 1, false)); // another replica, still at 5
      server.streamsWork = false;
      server.endStream();
      await(() -> server.polls >= 3);
      assertThat(client.boolVariation("aa", USER, false)).isTrue();
    }
  }

  @Test
  void repairingAGapDoesNotTurnBackTimeEither() {
    server.snapshot = snapshot("d1", 5, flag("aa", 1, false)); // a replica still at 5
    try (var client = client()) {
      server.send(patch("d1", 6, flag("aa", 2, true)));
      await(() -> client.boolVariation("aa", USER, false));
      server.streamsWork = false;
      server.send(patch("d1", 9, flag("bb", 9, true))); // 7 and 8 never came
      await(() -> server.polls >= 1);
      LockSupport.parkNanos(Duration.ofMillis(100).toNanos());
      assertThat(client.boolVariation("aa", USER, false)).isTrue();
    }
  }

  @Test
  void keepsTheLastFlagsWhileNothingWorks() {
    try (var client = client(b -> b.pollInterval(Duration.ofMillis(100)))) {
      server.streamsWork = false;
      server.pollsWork = false;
      server.endStream();
      await(() -> client.state() == ClientState.STALE);
      assertThat(client.boolVariation("bb", USER, false)).isTrue();
      server.greeting = "";
      server.streamsWork = true;
      await(() -> client.state() == ClientState.READY);
      assertThat(server.positions.getLast()).as("nothing was missed").isEqualTo("d1-5");
    }
  }

  @Test
  void eventsFromANewerServerDoNoHarm() {
    server.pollsWork = false;
    try (var client = client()) {
      server.send("event: notice\nretry: 10\ndata: hello\n\n"); // no change number: skipped
      server.send(
          patch(
              "d1",
              6,
              flag("aa", 2, true)
                  .replace("{\"variation\":\"on\"}", "{\"schedule\":[]}"))); // can't use it
      await(
          () ->
              client.boolVariationDetail("aa", USER, false).reason()
                      instanceof Reason.Error(ErrorKind kind)
                  && kind == ErrorKind.MALFORMED_FLAG);
      assertThat(client.boolVariation("bb", USER, false)).as("only that flag").isTrue();
      server.greeting = put("d1", 7, flag("aa", 3, true));
      server.send("event: rename\nid: d1-7\ndata: {}\n\n"); // a change it doesn't understand
      await(() -> client.boolVariation("aa", USER, false));
      assertThat(server.positions).containsExactly("none", "none");
    }
  }

  @Test
  void closeEndsTheStreamAndKeepsAnswering() {
    var client = client();
    client.close();
    client.close();
    server.send(patch("d1", 6, flag("bb", 2, false)));
    LockSupport.parkNanos(Duration.ofMillis(1_200).toNanos());
    assertThat(server.positions).as("no new connection").hasSize(1);
    assertThat(client.boolVariation("bb", USER, false)).isTrue();
  }

  /** The same promise as for polling: see FlagPoleClientTest#nothingAboutUsersIsEverSent. */
  @Test
  void nothingAboutUsersIsEverSent() {
    String secret = "s3cret";
    EvalContext user =
        EvalContext.builder("user-" + secret)
            .attribute("city", "city-" + secret)
            .attribute("name-" + secret, 424242)
            .build();
    try (var client = client()) {
      for (int i = 0; i < 2; i++) {
        client.boolVariation("aa", user, false);
        client.stringVariationDetail("bb", user, "x");
        int before = server.positions.size();
        server.endStream();
        await(() -> server.positions.size() > before);
      }
      server.streamsWork = false;
      server.endStream();
      await(() -> server.polls > 0);
    }
    assertThat(server.received)
        .hasSizeGreaterThan(3)
        .allMatch(r -> r.startsWith("GET /sdk/v1/projects/p1/environments/dev/"))
        .noneMatch(r -> r.contains(secret) || r.contains("424242"));
    assertThat(server.headerNames)
        .isSubsetOf(
            "Accept",
            "If-none-match",
            "Last-event-id",
            "Host",
            "User-agent",
            "Connection",
            "Content-length");
  }

  private FlagPoleClient client() {
    return client(b -> b);
  }

  private FlagPoleClient client(UnaryOperator<Builder> settings) {
    return settings
        .apply(
            FlagPoleClient.builder()
                .baseUrl("http://127.0.0.1:" + server.port())
                .project("p1")
                .environment("dev"))
        .build();
  }

  private static String flag(String key, int configVersion, boolean on) {
    return ("{\"key\":\"%s\",\"type\":\"boolean\",\"variations\":[{\"key\":\"off\",\"value\":false},"
            + "{\"key\":\"on\",\"value\":true}],\"salt\":\"s\",\"version\":1,\"configVersion\":%d,"
            + "\"config\":{\"enabled\":true,\"offVariation\":\"off\",\"targets\":{},\"rules\":[],"
            + "\"fallthrough\":{\"variation\":\"%s\"}}}")
        .formatted(key, configVersion, on ? "on" : "off");
  }

  private static void await(BooleanSupplier condition) {
    long deadline = System.nanoTime() + Duration.ofSeconds(8).toNanos();
    while (!condition.getAsBoolean()) {
      assertThat(System.nanoTime()).as("gave up waiting").isLessThan(deadline);
      LockSupport.parkNanos(Duration.ofMillis(5).toNanos());
    }
  }
}
