package io.github.yashhkataria.flagpole.server;

import io.github.yashhkataria.flagpole.json.FlagJson;
import java.util.UUID;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.JsonNode;

/** Small helpers for calling the API in tests. */
@TestComponent
public class TestApi {

  public static final String CHECKOUT =
      """
      {"key": "new-checkout", "description": "d", "type": "boolean",
       "variations": [{"key": "off", "value": false}, {"key": "on", "value": true}]}
      """;

  private final MockMvcTester mvc;

  TestApi(MockMvcTester mvc) {
    this.mvc = mvc;
  }

  /** Sends a request; {@code body} and {@code ifMatch} may be null. */
  public MvcTestResult send(HttpMethod method, String path, String body, Object ifMatch) {
    var request = mvc.method(method).uri(path).header("X-Actor", "tester");
    if (body != null) {
      request.contentType(MediaType.APPLICATION_JSON).content(body);
    }
    if (ifMatch != null) {
      request.header("If-Match", "\"" + ifMatch + "\"");
    }
    return request.exchange();
  }

  public JsonNode get(String path) {
    return json(send(HttpMethod.GET, path, null, null));
  }

  /** The body of a successful response; fails the test on any other. */
  public static JsonNode json(MvcTestResult result) {
    int status = result.getResponse().getStatus();
    String body =
        new String(
            result.getResponse().getContentAsByteArray(), java.nio.charset.StandardCharsets.UTF_8);
    if (status >= 300) {
      throw new AssertionError("HTTP " + status + ": " + body);
    }
    return FlagJson.parse(body);
  }

  /** Creates a project and returns its base path. */
  public String newProject() {
    String key = "p-" + UUID.randomUUID();
    json(
        send(
            HttpMethod.POST, "/api/v1/projects", "{\"key\":\"" + key + "\",\"name\":\"T\"}", null));
    return "/api/v1/projects/" + key;
  }

  /** A new project with the flag {@code new-checkout}. */
  public String projectWithFlag() {
    String project = newProject();
    json(send(HttpMethod.POST, project + "/flags", CHECKOUT, null));
    return project;
  }

  /** An enabled configuration that serves this variation to everyone. */
  public static String serving(String variation) {
    return "{\"enabled\":true,\"offVariation\":\"off\",\"fallthrough\":{\"variation\":\""
        + variation
        + "\"}}";
  }
}
