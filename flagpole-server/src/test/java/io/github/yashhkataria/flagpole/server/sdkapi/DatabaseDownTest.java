package io.github.yashhkataria.flagpole.server.sdkapi;

import static io.github.yashhkataria.flagpole.server.TestApi.serving;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.yashhkataria.flagpole.server.IntegrationTest;
import io.github.yashhkataria.flagpole.server.TestApi;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Uses a server and Postgres of its own, because it freezes the database. */
@IntegrationTest
@TestPropertySource(
    properties = {
      "spring.datasource.hikari.connection-timeout=1000",
      "spring.datasource.hikari.validation-timeout=500",
      "spring.datasource.hikari.data-source-properties.socketTimeout=1"
    })
@DirtiesContext
class DatabaseDownTest {

  @Autowired TestApi api;
  @Autowired Snapshots snapshots;
  @Autowired PostgreSQLContainer postgres;

  @Test
  void writesFailWith503AndSnapshotsAreStillServed() {
    String p = api.projectWithFlag();
    snapshots.refresh();
    String project = p.substring(p.lastIndexOf('/') + 1);
    String sdk = "/sdk/v1/projects/" + project + "/environments/dev/flags";

    var docker = postgres.getDockerClient();
    docker.pauseContainerCmd(postgres.getContainerId()).exec();
    try {
      var write =
          api.send(HttpMethod.PUT, p + "/flags/new-checkout/environments/dev", serving("on"), 1);
      assertThat(write).hasStatus(503);
      assertThat(write.getResponse().getHeader("Retry-After")).isEqualTo("5");
      snapshots.poll(); // fails quietly
      assertThat(api.get(sdk).at("/flags")).hasSize(1);
    } finally {
      docker.unpauseContainerCmd(postgres.getContainerId()).exec();
    }
  }
}
