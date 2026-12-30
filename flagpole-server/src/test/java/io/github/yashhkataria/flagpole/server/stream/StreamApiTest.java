package io.github.yashhkataria.flagpole.server.stream;

import static io.github.yashhkataria.flagpole.server.TestApi.json;
import static io.github.yashhkataria.flagpole.server.TestApi.serving;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.yashhkataria.flagpole.server.IntegrationTest;
import io.github.yashhkataria.flagpole.server.TestApi;
import java.io.IOException;
import java.time.Duration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;

@IntegrationTest
@Timeout(30)
class StreamApiTest {

  private static final String DEV = "/flags/new-checkout/environments/dev";

  @Autowired TestApi api;
  @Autowired JdbcClient jdbc;
  @LocalServerPort int port;

  private String p; // the API path of a new project with one flag, whose creation is change 1
  private String project;
  private String db;

  @BeforeEach
  void newProject() {
    p = api.projectWithFlag();
    project = p.substring(p.lastIndexOf('/') + 1);
    db = jdbc.sql("SELECT id FROM database_identity").query(String.class).single();
  }

  private RawStream open(Object lastSeq) throws IOException {
    return new RawStream(port, project, lastSeq == null ? null : db + "-" + lastSeq);
  }

  private void save(String variation, int version) {
    json(api.send(HttpMethod.PUT, p + DEV, serving(variation), version));
  }

  @Test
  void everythingFirstAndThenEachChange() throws IOException {
    try (var stream = open(null)) {
      assertThat(stream.status).contains("200");
      assertThat(stream.next()).isIn("put " + db + "-1", "put " + db + "-0");
      save("on", 1);
      String next = stream.next();
      assertThat(next.equals("patch " + db + "-1") ? stream.next() : next)
          .isEqualTo("patch " + db + "-2");
      api.send(HttpMethod.DELETE, p + "/flags/new-checkout", null, null);
      assertThat(stream.next()).isEqualTo("delete " + db + "-3");
    }
  }

  @Test
  void anAppThatWasAwayGetsExactlyWhatItMissed() throws IOException {
    save("on", 1);
    save("off", 2);
    save("on", 3);
    waitFor(4);
    try (var stream = open(2)) {
      assertThat(stream.next()).isEqualTo("patch " + db + "-3");
      assertThat(stream.next()).isEqualTo("patch " + db + "-4");
    }
    try (var stream = open(4)) { // missed nothing: the next event is the next change
      save("off", 4);
      assertThat(stream.next()).isEqualTo("patch " + db + "-5");
    }
  }

  @Test
  void whoCannotBeToldTheDifferenceGetsEverything() throws IOException {
    save("on", 1);
    waitFor(2);
    for (String id : new String[] {"0123456789ab-1", "nonsense", "-", db + "-999"}) {
      try (var stream = new RawStream(port, project, id)) {
        assertThat(stream.next()).as(id).isEqualTo("put " + db + "-2");
      }
    }
  }

  /** Changes deleted after 7 days leave a gap no list of changes can close. */
  @Test
  void anAppAwayForTooLongGetsEverything() throws IOException {
    save("on", 1);
    save("off", 2);
    waitFor(3);
    jdbc.sql("DELETE FROM change_events WHERE project_key = ? AND seq <= 2")
        .param(project)
        .update();
    // Forget what this replica remembers, as after a restart.
    jdbc.sql("UPDATE environments SET sequence = sequence + 5000 WHERE project_key = ?")
        .param(project)
        .update();
    save("on", 3);
    waitFor(5004);
    try (var stream = open(1)) {
      assertThat(stream.next()).isEqualTo("put " + db + "-5004");
    }
  }

  @Test
  void anAppThatStopsReadingHoldsUpNobody() throws IOException {
    try (var frozen = open(null);
        var healthy = open(null)) {
      healthy.next();
      int version = 1;
      long slowest = 0;
      // Far more than the frozen one's buffers hold.
      String big = "\"" + "x".repeat(2_000) + "\"";
      String users = ("," + big).repeat(100).replace("xxx\"", "%d\"");
      for (int i = 0; i < 40; i++) {
        String config =
            serving(i % 2 == 0 ? "on" : "off")
                .replace(
                    "\"fallthrough\"",
                    "\"targets\":{\"on\":[" + unique(users, i) + "]},\"fallthrough\"");
        long start = System.nanoTime();
        json(api.send(HttpMethod.PUT, p + DEV, config, version++));
        while (!healthy.next().equals("patch " + db + "-" + (i + 2))) {}
        slowest = Math.max(slowest, System.nanoTime() - start);
      }
      assertThat(Duration.ofNanos(slowest)).isLessThan(Duration.ofSeconds(3));
      assertThat(frozen.socket.isConnected()).isTrue();
    }
  }

  /** 100 different user ids of about 2 KB each. */
  private static String unique(String template, int round) {
    StringBuilder out = new StringBuilder();
    String[] parts = template.substring(1).split("%d");
    for (int i = 0; i < parts.length; i++) {
      out.append(parts[i]);
      if (i < parts.length - 1) {
        out.append(round).append('-').append(i);
      }
    }
    return out.toString();
  }

  @Test
  void unknownEnvironmentsAreRefused() throws IOException {
    try (var stream = new RawStream(port, "no-such-project", null)) {
      assertThat(stream.status).contains("404");
    }
  }

  private void waitFor(long seq) throws IOException {
    long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
    while (api.get("/sdk/v1/projects/" + project + "/environments/dev/flags").at("/seq").longValue()
        < seq) {
      assertThat(System.nanoTime()).isLessThan(deadline);
      Thread.onSpinWait();
    }
  }
}
