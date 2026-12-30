package io.github.yashhkataria.flagpole.server;

import java.nio.file.Path;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** FlagPole's own settings; each has an environment variable (see the README). */
@ConfigurationProperties("flagpole")
public record FlagPoleProperties(Seed seed, Snapshot snapshot, Events events) {

  /**
   * @param dir folder of flag documents created at startup if missing
   */
  public record Seed(Path dir) {}

  /**
   * @param refreshInterval how often a replica catches up from the change log
   */
  public record Snapshot(Duration refreshInterval) {}

  /**
   * @param retention how long change events are kept
   */
  public record Events(Duration retention, Duration cleanupInterval) {}
}
