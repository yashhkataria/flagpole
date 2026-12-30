package io.github.yashhkataria.flagpole.server.admin;

import static io.github.yashhkataria.flagpole.server.TestApi.CHECKOUT;
import static io.github.yashhkataria.flagpole.server.TestApi.json;
import static io.github.yashhkataria.flagpole.server.TestApi.serving;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.yashhkataria.flagpole.server.IntegrationTest;
import io.github.yashhkataria.flagpole.server.TestApi;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.JsonNode;

@IntegrationTest
class AdminApiTest {

  private static final String FLAG = "/flags/new-checkout";
  private static final String DEV = "/flags/new-checkout/environments/dev";

  @Autowired TestApi api;
  @Autowired MockMvcTester mvc;
  @Autowired JdbcClient jdbc;

  @Test
  void wholeLifeOfAFlag() {
    String p = api.newProject();
    JsonNode created = json(api.send(HttpMethod.POST, p + "/flags", CHECKOUT, null));
    assertThat(created.at("/version").intValue()).isEqualTo(1);
    assertThat(created.at("/salt").stringValue()).hasSize(32);
    assertThat(created.at("/environments/dev/config/enabled").booleanValue()).isFalse();
    assertThat(created.at("/environments/prod/config/offVariation").stringValue()).isEqualTo("off");

    // Edit dev, then evaluate: the answer is visible immediately, and only in dev.
    JsonNode saved = json(api.send(HttpMethod.PUT, p + DEV, serving("on"), 1));
    assertThat(saved.at("/version").intValue()).isEqualTo(2);
    assertThat(evaluate(p, "dev").at("/variation").stringValue()).isEqualTo("on");
    assertThat(evaluate(p, "dev").at("/reason").stringValue()).isEqualTo("FALLTHROUGH");
    assertThat(evaluate(p, "prod").at("/reason").stringValue()).isEqualTo("OFF");

    // The kill switch needs no If-Match; pressing it twice changes nothing the second time.
    for (int i = 0; i < 2; i++) {
      JsonNode off =
          json(api.send(HttpMethod.POST, p + DEV + "/toggle", "{\"enabled\":false}", null));
      assertThat(off.at("/version").intValue()).isEqualTo(3);
    }
    assertThat(evaluate(p, "dev").at("/value").booleanValue()).isFalse();

    assertThat(api.send(HttpMethod.DELETE, p + "/flags/new-checkout", null, null)).hasStatus(204);
    assertThat(evaluate(p, "dev").at("/reason").stringValue()).isEqualTo("FLAG_NOT_FOUND");
    assertThat(api.get(p + "/flags?env=dev")).isEmpty();
    assertThat(api.send(HttpMethod.PUT, p + DEV, serving("on"), 3)).hasStatus(409);
    assertThat(api.send(HttpMethod.POST, p + "/flags", CHECKOUT, null)).hasStatus(409);

    // Newest first, with the versions before and after each change.
    JsonNode audit = api.get(p + "/flags/new-checkout/audit");
    assertThat(audit.findValuesAsString("action"))
        .containsExactly("flag.archive", "config.toggle", "config.update", "flag.create");
    JsonNode toggle = audit.get(1);
    assertThat(toggle.at("/fromVersion").intValue()).isEqualTo(2);
    assertThat(toggle.at("/toVersion").intValue()).isEqualTo(3);
    assertThat(api.get(p + DEV + "/versions/2").at("/config/enabled").booleanValue()).isTrue();
    assertThat(api.get(p + DEV + "/versions/3").at("/config/enabled").booleanValue()).isFalse();
    JsonNode archive = audit.get(0); // a change to the flag itself: the flag's versions
    assertThat(archive.at("/env").isNull()).isTrue();
    assertThat(archive.at("/toVersion").intValue()).isEqualTo(2);
    assertThat(api.get(p + FLAG + "/versions/1").at("/archived").booleanValue()).isFalse();
    assertThat(api.get(p + FLAG + "/versions/2").at("/archived").booleanValue()).isTrue();
    assertThat(audit.get(3).at("/fromVersion").isNull()).isTrue();
    assertThat(toggle.at("/env").stringValue()).isEqualTo("dev");
    assertThat(toggle.at("/actor").stringValue()).isEqualTo("tester");
    assertThat(toggle.at("/requestId").stringValue()).isNotBlank();
    JsonNode older =
        api.get(p + "/flags/new-checkout/audit?limit=1&before=" + toggle.at("/id").longValue());
    assertThat(older.findValuesAsString("action")).containsExactly("config.update");
  }

  @Test
  void savingAnOldVersionAgainUndoesAChange() {
    String p = api.projectWithFlag();
    json(api.send(HttpMethod.PUT, p + DEV, serving("on"), 1));
    json(api.send(HttpMethod.PUT, p + DEV, serving("off"), 2));

    JsonNode two = api.get(p + DEV + "/versions/2");
    JsonNode undone = json(api.send(HttpMethod.PUT, p + DEV, two.at("/config").toString(), 3));
    assertThat(undone.at("/version").intValue()).isEqualTo(4); // history only grows
    assertThat(undone.at("/config")).isEqualTo(two.at("/config"));
    assertThat(evaluate(p, "dev").at("/variation").stringValue()).isEqualTo("on");
    assertThat(api.get(p + DEV + "/versions/2")).isEqualTo(two);
  }

  @Test
  void postgresRefusesToLinkAFlagToAnotherProjectsEnvironment() {
    String withFlag = api.projectWithFlag();
    String project = withFlag.substring(withFlag.lastIndexOf('/') + 1);
    jdbc.sql("INSERT INTO environments (project_key, env_id, name) VALUES ('default', ?, 'x')")
        .param(project)
        .update();
    // The environment exists, but in the project "default".
    assertThatThrownBy(
            () ->
                jdbc.sql(
                        """
                        INSERT INTO flag_configs (project_key, flag_key, env_id, version)
                        VALUES (?, 'new-checkout', ?, 1)
                        """)
                    .params(project, project)
                    .update())
        .isInstanceOf(DataIntegrityViolationException.class);
    jdbc.sql("DELETE FROM environments WHERE env_id = ?").param(project).update();
  }

  @Test
  void projectsDontSeeEachOthersFlags() {
    String a = api.projectWithFlag();
    String b = api.projectWithFlag(); // the same key in both
    json(api.send(HttpMethod.PUT, a + DEV, serving("on"), 1));
    assertThat(evaluate(a, "dev").at("/variation").stringValue()).isEqualTo("on");
    assertThat(evaluate(b, "dev").at("/variation").stringValue()).isEqualTo("off");

    String empty = api.newProject();
    assertThat(api.get(empty + "/flags?env=dev")).isEmpty();
    assertThat(api.send(HttpMethod.GET, empty + "/flags/new-checkout", null, null)).hasStatus(404);
  }

  @Test
  void changingAFlagChecksEveryEnvironment() {
    String p = api.newProject();
    String colours =
        """
        {"key": "colour", "type": "string", "variations": [{"key": "red", "value": "#f00"},
          {"key": "blue", "value": "#00f"}, {"key": "green", "value": "#0f0"}]}
        """;
    json(api.send(HttpMethod.POST, p + "/flags", colours, null));
    String green =
        "{\"enabled\":true,\"offVariation\":\"red\",\"fallthrough\":{\"variation\":\"green\"}}";
    json(api.send(HttpMethod.PUT, p + "/flags/colour/environments/prod", green, 1));

    MvcTestResult removesGreen =
        api.send(
            HttpMethod.PATCH,
            p + "/flags/colour",
            "{\"variations\":[{\"key\":\"red\",\"value\":\"a\"},{\"key\":\"blue\",\"value\":\"b\"}]}",
            1);
    assertThat(removesGreen).hasStatus(400);
    assertThat(body(removesGreen)).contains("environments.prod.fallthrough.variation");

    JsonNode patched =
        json(api.send(HttpMethod.PATCH, p + "/flags/colour", "{\"description\":\"hi\"}", 1));
    assertThat(patched.at("/version").intValue()).isEqualTo(2);
    assertThat(patched.at("/variations")).hasSize(3);
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      quoteCharacter = '`',
      textBlock =
          """
      PUT  | /flags/new-checkout/environments/dev  | {"enabled":true}                | 1    | 400 | "path":"offVariation"
      PUT  | /flags/new-checkout/environments/dev  | {"enabled":true,"offVariation":"off","fallthrough":{"variation":"maybe"}} | 1 | 400 | "path":"fallthrough.variation"
      PUT  | /flags/new-checkout/environments/dev  | {"enabled":true,"offVariation":"off","fallthrough":{"variation":"on"}}    | 9 | 409 | "currentVersion":1
      PUT  | /flags/new-checkout/environments/dev  | {}                              |      | 428 | If-Match
      PUT  | /flags/new-checkout/environments/uat  | {"enabled":true,"offVariation":"off","fallthrough":{"variation":"on"}}    | 1 | 404 | environment uat
      PUT  | /flags/new-checkout/environments/dev  | {nope                           | 1    | 400 | not valid JSON
      POST | /flags                                | {"key":"X","type":"boolean"}    |      | 400 | "path":"key"
      POST | /flags                                | {"key":"ab","type":"json"}      |      | 400 | unknown type
      POST | /flags/nope/environments/dev/toggle   | {"enabled":true}                |      | 404 | flag nope
      POST | /flags/new-checkout/environments/dev/toggle | {"enabled":"yes"}         |      | 400 | must be true or false
      POST | /evaluate                             | {"flagKey":"new-checkout","env":"dev","context":{"attributes":{"x":[]}}} | | 400 | context.attributes.x
      GET  | /flags                                |                                 |      | 400 | env
      GET  | /flags/new-checkout/versions/9        |                                 |      | 404 | version 9
      GET  | /flags/new-checkout/environments/dev/versions/9 |                       |      | 404 | version 9
      GET  | /flags/new-checkout/environments/dev/versions/x |                       |      | 400 | version
      GET  | /flags/new-checkout/audit?limit=5000  |                                 |      | 400 | limit
      """)
  void errorsAreProblemDetails(
      String method, String path, String body, Integer ifMatch, int status, String contains) {
    MvcTestResult result =
        api.send(HttpMethod.valueOf(method), api.projectWithFlag() + path, body, ifMatch);
    assertThat(result).hasStatus(status);
    assertThat(result.getResponse().getContentType()).startsWith("application/problem+json");
    assertThat(result.getResponse().getHeader("X-Request-Id")).isNotBlank();
    assertThat(body(result)).contains(contains);
  }

  @Test
  void bodiesOverTheLimitAndOtherContentTypesAreRefused() {
    String p = api.projectWithFlag();
    String big = "{\"description\":\"" + "x".repeat(256 * 1024) + "\"}";
    assertThat(api.send(HttpMethod.PATCH, p + "/flags/new-checkout", big, 1)).hasStatus(400);
    assertThat(mvc.post().uri(p + "/import").contentType("text/plain").content("{}"))
        .hasStatus(415);
  }

  @Test
  void exportThenImportKeepsTheSaltAndSkipsWhatExists() {
    String from = api.projectWithFlag();
    json(api.send(HttpMethod.PUT, from + DEV, serving("on"), 1));
    String exported = api.get(from + "/export").toString();

    String to = api.newProject();
    JsonNode first = json(api.send(HttpMethod.POST, to + "/import", exported, null));
    assertThat(first.at("/created")).hasSize(1);
    assertThat(api.get(to + "/export").toString()).isEqualTo(exported);

    JsonNode second = json(api.send(HttpMethod.POST, to + "/import", exported, null));
    assertThat(second.at("/created")).isEmpty();
    assertThat(second.at("/skipped")).hasSize(1);
  }

  @Test
  void importIsAllOrNothing() {
    String p = api.newProject();
    String badSecond =
        "{\"flags\":["
            + CHECKOUT
            + ",{\"key\":\"second\",\"type\":\"boolean\","
            + "\"variations\":[{\"key\":\"off\",\"value\":false},{\"key\":\"on\",\"value\":true}],"
            + "\"environments\":{\"uat\":"
            + serving("on")
            + "}}]}";
    MvcTestResult result = api.send(HttpMethod.POST, p + "/import", badSecond, null);
    assertThat(result).hasStatus(400);
    assertThat(body(result)).contains("flags[1].environments.uat");
    assertThat(api.get(p + "/flags?env=dev")).isEmpty();
  }

  @Test
  void importRefusesTheSameKeyTwice() {
    String p = api.newProject();
    String twice = "{\"flags\":[" + CHECKOUT + "," + CHECKOUT + "]}";
    MvcTestResult result = api.send(HttpMethod.POST, p + "/import", twice, null);
    assertThat(result).hasStatus(400);
    assertThat(body(result)).contains("flags[1].key");
  }

  private JsonNode evaluate(String project, String env) {
    return json(
        api.send(
            HttpMethod.POST,
            project + "/evaluate",
            "{\"flagKey\":\"new-checkout\",\"env\":\""
                + env
                + "\",\"context\":{\"userId\":\"u1\"}}",
            null));
  }

  private static String body(MvcTestResult result) {
    return new String(result.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
  }
}
