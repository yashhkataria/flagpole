package io.github.yashhkataria.flagpole.server.sdkapi;

import static io.github.yashhkataria.flagpole.server.TestApi.json;
import static io.github.yashhkataria.flagpole.server.TestApi.serving;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.yashhkataria.flagpole.json.FlagJson;
import io.github.yashhkataria.flagpole.server.IntegrationTest;
import io.github.yashhkataria.flagpole.server.TestApi;
import io.github.yashhkataria.flagpole.server.store.ChangeEvents;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import tools.jackson.databind.JsonNode;

@IntegrationTest
class SnapshotApiTest {

  private static final String DEV = "/flags/new-checkout/environments/dev";

  @Autowired TestApi api;
  @Autowired MockMvcTester mvc;
  @Autowired Snapshots snapshots;
  @Autowired ChangeEvents events;
  @Autowired JdbcClient jdbc;

  @Test
  void followsChangesAndAnswers304WhenNothingChanged() {
    String p = api.projectWithFlag();
    String url = sdk(p);
    assertThat(mvc.get().uri(url)).hasStatus(404); // not picked up yet
    snapshots.refresh();
    JsonNode first = api.get(url);
    assertThat(first.at("/seq").longValue()).isEqualTo(1);
    assertThat(first.at("/flags/0/config/enabled").booleanValue()).isFalse();
    assertThat(mvc.get().uri(url)).hasHeader("ETag", "\"1\"");
    assertThat(mvc.get().uri(url).header("If-None-Match", "\"1\"")).hasStatus(304);

    // Two changes before one refresh: replaying must give each change its own version.
    json(api.send(HttpMethod.PATCH, p + "/flags/new-checkout", "{\"description\":\"x\"}", 1));
    json(api.send(HttpMethod.PUT, p + DEV, serving("on"), 1));
    assertThat(events.after(projectOf(p), "dev", 1, 10))
        .extracting(e -> FlagJson.parse(e.payload()))
        .extracting(e -> e.at("/version").intValue() + "/" + e.at("/configVersion").intValue())
        .containsExactly("2/1", "2/2");
    snapshots.refresh();
    assertThat(mvc.get().uri(url).header("If-None-Match", "\"1\"")).hasStatus(200);
    JsonNode second = api.get(url);
    assertThat(second.at("/flags/0/configVersion").intValue()).isEqualTo(2);

    // Replaying changes and loading from the tables must agree, byte for byte: replicas share
    // ETags.
    long seq = second.at("/seq").longValue();
    jdbc.sql("UPDATE environments SET sequence = sequence + 5000 WHERE project_key = ?")
        .param(projectOf(p))
        .update();
    snapshots.refresh();
    JsonNode reloaded = api.get(url);
    assertThat(reloaded.at("/seq").longValue()).isEqualTo(seq + 5000);
    assertThat(reloaded.at("/flags")).isEqualTo(second.at("/flags"));
    assertThat(reloaded.at("/flags").toString()).isEqualTo(second.at("/flags").toString());
  }

  @Test
  void archivedFlagsDisappear() {
    String p = api.projectWithFlag();
    snapshots.refresh();
    api.send(HttpMethod.DELETE, p + "/flags/new-checkout", null, null);
    snapshots.refresh();
    assertThat(api.get(sdk(p)).at("/flags")).isEmpty();
  }

  @Test
  void reloadsWhenTheChangesItMissedWereCleanedUp() {
    String p = api.projectWithFlag();
    snapshots.refresh();
    json(api.send(HttpMethod.PUT, p + DEV, serving("on"), 1));
    json(api.send(HttpMethod.PUT, p + DEV, serving("off"), 2));
    // Change 2 is 8 days old and gets deleted; change 3 is recent and stays.
    jdbc.sql(
            "UPDATE change_events SET created_at = now() - interval '8 days'"
                + " WHERE project_key = ? AND seq = 2")
        .param(projectOf(p))
        .update();
    assertThat(events.deleteOlderThan(Duration.ofDays(7), 100)).isEqualTo(1);

    snapshots.refresh();
    JsonNode body = api.get(sdk(p));
    assertThat(body.at("/seq").longValue()).isEqualTo(3);
    assertThat(body.at("/flags/0/configVersion").intValue()).isEqualTo(3);
  }

  private static String projectOf(String path) {
    return path.substring(path.lastIndexOf('/') + 1);
  }

  private static String sdk(String project) {
    return "/sdk/v1/projects/" + projectOf(project) + "/environments/dev/flags";
  }
}
