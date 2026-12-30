package io.github.yashhkataria.flagpole.server.stream;

import static io.github.yashhkataria.flagpole.server.TestApi.json;
import static io.github.yashhkataria.flagpole.server.TestApi.serving;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.yashhkataria.flagpole.server.FlagPoleServerApplication;
import io.github.yashhkataria.flagpole.server.IntegrationTest;
import io.github.yashhkataria.flagpole.server.TestApi;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;

/** A second server on the same Postgres and Redis. Changes are made on the first one. */
@IntegrationTest
@Timeout(60)
class ReplicasTest {

  private static final String DEV = "/flags/new-checkout/environments/dev";

  @Autowired TestApi api;
  @Autowired JdbcClient jdbc;
  @Autowired JdbcConnectionDetails postgres;
  @Autowired DataRedisConnectionDetails redis;

  @Test
  void aChangeOnOneServerReachesAppsOnTheOtherThroughRedis() throws IOException {
    String p = api.projectWithFlag();
    // Its own poll is an hour away, so only Redis can bring the change.
    try (var other = replica("--flagpole.snapshot.refresh-interval=1h");
        var stream = new RawStream(port(other), project(p), null)) {
      stream.next();
      json(api.send(HttpMethod.PUT, p + DEV, serving("on"), 1));
      assertThat(stream.next()).isEqualTo("patch " + db() + "-2");
    }
  }

  @Test
  void withoutRedisAServerStartsAndPollsForChanges() throws IOException {
    String p = api.projectWithFlag();
    try (var other =
            replica("--flagpole.snapshot.refresh-interval=1s", "--spring.data.redis.port=1");
        var stream = new RawStream(port(other), project(p), null)) {
      stream.next();
      json(api.send(HttpMethod.PUT, p + DEV, serving("on"), 1));
      assertThat(stream.next()).isEqualTo("patch " + db() + "-2");
    }
  }

  @Test
  void stoppingAServerEndsItsStreamsAtOnceAndTheOtherContinuesThem() throws IOException {
    String p = api.projectWithFlag();
    json(api.send(HttpMethod.PUT, p + DEV, serving("on"), 1));
    String last;
    var other = replica("--flagpole.snapshot.refresh-interval=1h");
    try (var stream = new RawStream(port(other), project(p), null)) {
      last = stream.next().split(" ")[1];
      long start = System.nanoTime();
      other.close();
      assertThat(stream.next()).as("the end of the stream").isNull();
      assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(8));
    } finally {
      other.close();
    }
    json(api.send(HttpMethod.PUT, p + DEV, serving("off"), 2)); // while the app has no stream
    try (var restarted = replica("--flagpole.snapshot.refresh-interval=1h");
        var stream = new RawStream(port(restarted), project(p), last)) {
      // This server never saw change 3 happen; it finds it in Postgres' change log.
      assertThat(last).isEqualTo(db() + "-2");
      assertThat(stream.next()).isEqualTo("patch " + db() + "-3");
    }
  }

  @Test
  void aFullServerRefusesMoreStreams() throws IOException {
    String p = api.projectWithFlag();
    try (var other = replica("--flagpole.stream.max-connections=2")) {
      List<RawStream> open = new ArrayList<>();
      for (int i = 0; i < 3; i++) {
        open.add(new RawStream(port(other), project(p), null));
      }
      assertThat(open).extracting(s -> s.status.split(" ")[1]).containsExactly("200", "200", "503");
      for (RawStream s : open) {
        s.close();
      }
    }
  }

  private ConfigurableApplicationContext replica(String... settings) {
    List<String> args =
        new ArrayList<>(
            List.of(
                "--server.port=0",
                "--flagpole.seed.dir=build/no-seed-files",
                "--spring.datasource.url=" + postgres.getJdbcUrl(),
                "--spring.datasource.username=" + postgres.getUsername(),
                "--spring.datasource.password=" + postgres.getPassword(),
                "--spring.data.redis.host=" + redis.getStandalone().getHost(),
                "--spring.data.redis.port=" + redis.getStandalone().getPort()));
    for (String setting : settings) { // instead of the one above, if there is one
      String name = setting.substring(0, setting.indexOf('=') + 1);
      args.removeIf(a -> a.startsWith(name));
      args.add(setting);
    }
    return new SpringApplicationBuilder(FlagPoleServerApplication.class)
        .run(args.toArray(String[]::new));
  }

  private static int port(ConfigurableApplicationContext context) {
    return Integer.parseInt(context.getEnvironment().getProperty("local.server.port"));
  }

  private static String project(String path) {
    return path.substring(path.lastIndexOf('/') + 1);
  }

  private String db() {
    return jdbc.sql("SELECT id FROM database_identity").query(String.class).single();
  }
}
