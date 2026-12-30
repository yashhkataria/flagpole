package io.github.yashhkataria.flagpole.server;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** A throwaway Postgres, the same image as deploy/compose.yaml. */
@TestConfiguration(proxyBeanMethods = false)
public class PostgresContainer {

  @Bean
  @ServiceConnection
  PostgreSQLContainer postgres() {
    return new PostgreSQLContainer("postgres:18.7-alpine");
  }
}
