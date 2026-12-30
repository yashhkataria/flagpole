package io.github.yashhkataria.flagpole.server.web;

import static io.github.yashhkataria.flagpole.server.TestApi.json;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.yashhkataria.flagpole.server.IntegrationTest;
import io.github.yashhkataria.flagpole.server.TestApi;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import tools.jackson.databind.JsonNode;

/** How the dashboard is served, and the parts of the API only it relies on. */
@IntegrationTest
class DashboardTest {

  @Autowired TestApi api;
  @Autowired MockMvcTester mvc;

  @ParameterizedTest
  @CsvSource({
    "/index.html, text/html",
    "/js/app.js, text/javascript",
    "/css/app.css, text/css",
    "/icon.svg, image/svg+xml"
  })
  void filesAreServedAndNeverUsedStale(String path, String type) {
    var response = mvc.get().uri(path).exchange().getResponse();
    assertThat(response.getStatus()).isEqualTo(200);
    assertThat(response.getContentType()).startsWith(type);
    assertThat(response.getHeader("Cache-Control")).isEqualTo("no-cache");
  }

  @Test
  void theAddressAloneOpensIt() {
    assertThat(mvc.get().uri("/")).hasStatusOk().hasForwardedUrl("index.html");
  }

  @ParameterizedTest
  @ValueSource(strings = {"/index.html", "/js/app.js", "/api/v1/projects", "/api/v1/nope"})
  void browsersMayOnlyRunItsOwnScriptsAndNeverEmbedIt(String path) {
    var response = mvc.get().uri(path).exchange().getResponse();
    assertThat(response.getHeader("Content-Security-Policy"))
        .contains("default-src 'none'", "script-src 'self';", "frame-ancestors 'none'")
        .doesNotContain("unsafe");
    assertThat(response.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
  }

  @Test
  void namesInAnyScriptReachTheHistory() {
    String p = api.newProject();
    // As browsers and curl send it: UTF-8 bytes, which arrive as one character each.
    String wire = new String("यश é".getBytes(StandardCharsets.UTF_8), StandardCharsets.ISO_8859_1);
    assertThat(
            mvc.post()
                .uri(p + "/flags")
                .header("X-Actor", wire)
                .contentType("application/json")
                .content(TestApi.CHECKOUT))
        .hasStatus(201);
    assertThat(api.get(p + "/flags/new-checkout/audit").at("/0/actor").stringValue())
        .isEqualTo("यश é");
  }

  /**
   * A browser keeps an answer and later asks "is it still this one?" with the ETag it came with. A
   * flag's answer includes every environment's targeting, so the flag's own version is the wrong
   * label: the browser was told "unchanged" and showed old targeting, whose saves were refused.
   */
  @Test
  void browsersNeverShowAnOldFlagAfterASave() {
    String p = api.projectWithFlag();
    String flag = p + "/flags/new-checkout";
    for (String path :
        List.of(flag, p + "/flags?env=dev", flag + "/audit", "/api/v1/projects", p + "/export")) {
      var response = mvc.get().uri(path).exchange().getResponse();
      assertThat(response.getStatus()).isEqualTo(200);
      assertThat(response.getHeader("Cache-Control")).as(path).isEqualTo("no-store");
      assertThat(response.getHeader("ETag")).as(path).isNull();
    }
    json(api.send(HttpMethod.PUT, flag + "/environments/dev", TestApi.serving("on"), 1));
    // A browser that kept an answer from before this fix.
    var again = mvc.get().uri(flag).header("If-None-Match", "\"1\"").exchange();
    assertThat(again).hasStatus(200);
    assertThat(json(again).at("/environments/dev/version").intValue()).isEqualTo(2);
  }

  @Test
  void anOldDescriptionAndItsVariationsCanBeSavedAgain() {
    String p = api.projectWithFlag();
    String flag = p + "/flags/new-checkout";
    json(api.send(HttpMethod.PATCH, flag, "{\"description\":null}", 1));
    JsonNode one = api.get(flag + "/versions/1");
    String body =
        "{\"description\":"
            + one.at("/description")
            + ",\"variations\":"
            + one.at("/variations")
            + "}";
    JsonNode undone = json(api.send(HttpMethod.PATCH, flag, body, 2));
    assertThat(undone.at("/version").intValue()).isEqualTo(3);
    assertThat(undone.at("/description").stringValue()).isEqualTo("d");
  }

  @Test
  void theListHasWhatARowShows() {
    JsonNode row = api.get(api.projectWithFlag() + "/flags?env=prod").get(0);
    assertThat(row.at("/key").stringValue()).isEqualTo("new-checkout");
    assertThat(row.at("/description").stringValue()).isEqualTo("d");
    assertThat(row.at("/enabled").booleanValue()).isFalse();
    assertThat(row.at("/rules").intValue()).isZero();
  }
}
