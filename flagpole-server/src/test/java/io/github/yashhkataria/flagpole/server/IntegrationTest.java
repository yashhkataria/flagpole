package io.github.yashhkataria.flagpole.server;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.junit.jupiter.api.Tag;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;

/**
 * The whole server against a real Postgres and Redis. Classes share one server and database, so
 * each test works in a project of its own (see {@link TestApi#newProject}). Snapshots follow saves
 * but don't poll; a test that needs one up to date refreshes it.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Tag("docker")
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "flagpole.seed.dir=build/no-seed-files",
      "flagpole.snapshot.refresh-interval=1h",
      "spring.datasource.hikari.maximum-pool-size=30"
    })
@AutoConfigureMockMvc
@Import({PostgresContainer.class, RedisContainer.class, TestApi.class})
public @interface IntegrationTest {}
