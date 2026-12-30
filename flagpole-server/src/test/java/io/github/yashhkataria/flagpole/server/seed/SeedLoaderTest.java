package io.github.yashhkataria.flagpole.server.seed;

import static io.github.yashhkataria.flagpole.server.TestApi.json;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.yashhkataria.flagpole.server.IntegrationTest;
import io.github.yashhkataria.flagpole.server.TestApi;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;

@IntegrationTest
class SeedLoaderTest {

  private static final String FLAG = "/api/v1/projects/default/flags/calc-multiply";

  @Autowired SeedLoader loader;
  @Autowired TestApi api;

  @Test
  void createsMissingFlagsNeverOverwritesAndSkipsBadFiles(@TempDir Path dir) throws IOException {
    Files.writeString(dir.resolve("a-broken.json"), "{");
    Files.writeString(dir.resolve("b-invalid.json"), "{\"key\":\"bad\",\"type\":\"nope\"}");
    Files.copy(Path.of("../flags/calc-multiply.json"), dir.resolve("c.json"));

    loader.load(dir);
    var created = api.get(FLAG);
    assertThat(created.at("/environments/dev/config/rules")).hasSize(2);
    assertThat(created.at("/environments/prod/config/enabled").booleanValue()).isFalse();
    assertThat(api.send(HttpMethod.GET, "/api/v1/projects/default/flags/bad", null, null))
        .hasStatus(404);

    json(api.send(HttpMethod.POST, FLAG + "/environments/dev/toggle", "{\"enabled\":false}", null));
    var edited = api.get(FLAG);
    loader.load(dir);
    assertThat(api.get(FLAG)).isEqualTo(edited);
    assertThat(api.get(FLAG + "/audit")).hasSize(2); // created once, one toggle
  }
}
