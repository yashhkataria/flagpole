package io.github.yashhkataria.flagpole.server;

import java.nio.file.Path;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** FlagPole's own settings; each has an environment variable (see the README). */
@ConfigurationProperties("flagpole")
public record FlagPoleProperties(Seed seed, Snapshot snapshot, Stream stream, Events events) {

  /**
   * @param dir folder of flag documents created at startup if missing
   */
  public record Seed(Path dir) {}

  /**
   * @param refreshInterval how often a replica catches up from the change log
   */
  public record Snapshot(Duration refreshInterval) {}

  /**
   * @param maxConnections open streams per replica; more are refused with 503
   * @param pingInterval how often an idle stream shows that it is alive
   * @param maxAge streams are closed after about this long, so they spread over new replicas
   */
  public record Stream(int maxConnections, Duration pingInterval, Duration maxAge) {}

  /**
   * @param retention how long change events are kept
   */
  public record Events(Duration retention, Duration cleanupInterval) {}
}
