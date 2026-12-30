package io.github.yashhkataria.flagpole.server.sdkapi;

import static io.github.yashhkataria.flagpole.server.TestApi.json;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.yashhkataria.flagpole.core.model.EvalContext;
import io.github.yashhkataria.flagpole.json.FlagJson;
import io.github.yashhkataria.flagpole.sdk.ClientState;
import io.github.yashhkataria.flagpole.sdk.EvaluationDetail;
import io.github.yashhkataria.flagpole.sdk.FlagChange;
import io.github.yashhkataria.flagpole.sdk.FlagPoleClient;
import io.github.yashhkataria.flagpole.server.IntegrationTest;
import io.github.yashhkataria.flagpole.server.TestApi;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpMethod;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/** The real SDK over real HTTP against the real server: what an app in another repository gets. */
@IntegrationTest
class SdkAgainstServerTest {

  @Autowired TestApi api;
  @LocalServerPort int port;

  @Test
  void anAppFollowsAFlagThroughEveryTargetingPathAndTheKillSwitch() throws Exception {
    String p = api.newProject();
    var changes = new LinkedBlockingQueue<FlagChange>();
    try (FlagPoleClient client =
        FlagPoleClient.builder()
            .baseUrl("http://127.0.0.1:" + port)
            .project(p.substring(p.lastIndexOf('/') + 1))
            .environment("dev")
            .pollInterval(Duration.ofMillis(100))
            .build()) {
      assertThat(client.state()).as("a new project works at once").isEqualTo(ClientState.READY);
      client.onFlagChange("calc-multiply", changes::add);

      json(api.send(HttpMethod.POST, p + "/import", "{\"flags\":[" + calcMultiply() + "]}", null));
      assertThat(next(changes).kind()).isEqualTo(FlagChange.Kind.CREATED);

      assertThat(ask(client, EvalContext.builder("yash"))).isEqualTo("true TARGET_MATCH");
      assertThat(ask(client, EvalContext.builder("u").attribute("location", 28.46, 77.03)))
          .isEqualTo("true RULE_MATCH");
      assertThat(ask(client, EvalContext.builder("u").attribute("platform", "ios")))
          .isEqualTo("false FALLTHROUGH");
      long on =
          java.util.stream.IntStream.range(0, 2_000)
              .mapToObj(i -> EvalContext.builder("user-" + i).attribute("platform", "android"))
              .filter(
                  b ->
                      client.boolVariation(
                          "calc-multiply", b.attribute("appVersion", "5.1.0").build(), false))
              .count();
      assertThat(on).as("about 20% of Android users").isBetween(300L, 500L);

      json(
          api.send(
              HttpMethod.POST,
              p + "/flags/calc-multiply/environments/dev/toggle",
              "{\"enabled\":false}",
              null));
      assertThat(next(changes).configVersion()).isEqualTo(2);
      assertThat(ask(client, EvalContext.builder("yash"))).isEqualTo("false OFF");

      api.send(HttpMethod.DELETE, p + "/flags/calc-multiply", null, null);
      assertThat(next(changes).kind()).isEqualTo(FlagChange.Kind.REMOVED);
      assertThat(ask(client, EvalContext.builder("yash"))).isEqualTo("false FLAG_NOT_FOUND");
    }
  }

  /**
   * Keys and values belong to the app: typos, capitals, spaces and any script travel from the
   * dashboard's API through Postgres to the SDK unchanged, and each matches only itself.
   */
  @Test
  void keysAndValuesAreNeverChanged() {
    List<String> odd =
        List.of(
            "Delhi",
            "delhi",
            "DELHI",
            " Delhi",
            "Delhi ",
            "Dehli",
            "New  Delhi",
            "दिल्ली",
            "Zürich",
            "Zu\u0308rich",
            "🏙️",
            "\"quoted\"",
            "a\\b",
            "<b>",
            "null",
            "1.0");
    String p = api.newProject();
    ArrayNode rules = JsonNodeFactory.instance.arrayNode();
    ArrayNode variations = JsonNodeFactory.instance.arrayNode();
    for (int i = 0; i < odd.size(); i++) {
      variations.addObject().put("key", "v" + i).put("value", odd.get(i));
      ObjectNode rule = rules.addObject().put("id", "rule-" + i);
      // The same odd text as a key and as its value.
      rule.putArray("conditions")
          .addObject()
          .put("attribute", odd.get(i))
          .put("operator", "in")
          .putArray("values")
          .add(odd.get(i));
      rule.putObject("serve").put("variation", "v" + i);
    }
    ObjectNode flag = JsonNodeFactory.instance.objectNode();
    flag.put("key", "odd").put("type", "string").set("variations", variations);
    json(api.send(HttpMethod.POST, p + "/flags", flag.toString(), null));
    ObjectNode config = JsonNodeFactory.instance.objectNode();
    config.put("enabled", true).put("offVariation", "v0").set("rules", rules);
    config.putObject("fallthrough").put("variation", "v0");
    json(api.send(HttpMethod.PUT, p + "/flags/odd/environments/dev", config.toString(), 1));

    try (FlagPoleClient client =
        FlagPoleClient.builder()
            .baseUrl("http://127.0.0.1:" + port)
            .project(p.substring(p.lastIndexOf('/') + 1))
            .environment("dev")
            .pollInterval(Duration.ofMillis(100))
            .build()) {
      long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
      while (client.stringVariationDetail("odd", null, "").configVersion() != 2) {
        assertThat(System.nanoTime()).as("the save arrives within 5 s").isLessThan(deadline);
        LockSupport.parkNanos(Duration.ofMillis(5).toNanos());
      }
      for (String key : odd) {
        for (String value : odd) {
          var detail =
              client.stringVariationDetail(
                  "odd", EvalContext.builder("u").attribute(key, value).build(), "default");
          assertThat(detail.reason().kind())
              .as("key <%s>, value <%s>", key, value)
              .isEqualTo(key.equals(value) ? "RULE_MATCH" : "FALLTHROUGH");
          if (key.equals(value)) {
            assertThat(detail.value()).isEqualTo(value);
          }
        }
      }
    }
  }

  private static String ask(FlagPoleClient client, EvalContext.Builder user) {
    EvaluationDetail<Boolean> d = client.boolVariationDetail("calc-multiply", user.build(), false);
    return d.value() + " " + d.reason().kind();
  }

  private static FlagChange next(LinkedBlockingQueue<FlagChange> changes)
      throws InterruptedException {
    FlagChange change = changes.poll(5, TimeUnit.SECONDS);
    assertThat(change).as("a change within 5 s").isNotNull();
    return change;
  }

  /** The repository's own seed file. */
  private static String calcMultiply() throws IOException {
    byte[] seed =
        Files.readAllBytes(Path.of(System.getProperty("flagpole.flags"), "calc-multiply.json"));
    return FlagJson.parse(seed).toString();
  }
}
