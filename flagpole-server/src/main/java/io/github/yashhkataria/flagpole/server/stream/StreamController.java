package io.github.yashhkataria.flagpole.server.stream;

import io.github.yashhkataria.flagpole.server.FlagPoleProperties;
import io.github.yashhkataria.flagpole.server.sdkapi.Snapshots;
import io.github.yashhkataria.flagpole.server.stream.Channel.Joined;
import io.github.yashhkataria.flagpole.server.web.ApiException;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * Pushes changes to SDKs as server-sent events (design section 8). Each open stream keeps its
 * request thread, which is a virtual one and costs next to nothing while it waits.
 */
// AUTH: an SDK key will identify the project and environment (Phase 5A).
@RestController
class StreamController {

  private final Snapshots snapshots;
  private final Streams streams;
  private final FlagPoleProperties.Stream settings;

  StreamController(Snapshots snapshots, Streams streams, FlagPoleProperties properties) {
    this.snapshots = snapshots;
    this.streams = streams;
    this.settings = properties.stream();
  }

  @GetMapping("/sdk/v1/projects/{project}/environments/{env}/stream")
  void stream(
      @PathVariable String project,
      @PathVariable String env,
      @RequestHeader(name = "Last-Event-ID", required = false) String lastEventId,
      HttpServletResponse response)
      throws IOException {
    if (!snapshots.isLoaded()) {
      throw ApiException.unavailable("flags are still loading; try again");
    }
    Channel channel =
        streams
            .channel(project, env)
            .orElseThrow(
                () -> ApiException.notFound("environment " + env + " in project " + project));
    if (!streams.enter()) {
      throw ApiException.unavailable("this server has no free streams; try another or poll");
    }
    try {
      run(project, env, channel, Position.parse(lastEventId), response);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt(); // the server is stopping
    } finally {
      streams.exit();
    }
  }

  private void run(
      String project, String env, Channel channel, Position position, HttpServletResponse response)
      throws InterruptedException {
    // An app that knows more than this replica probably comes from another one that heard of a
    // change first. Look at Postgres before deciding who is right.
    boolean upToDate = !channel.isBehind(position) || snapshots.refresh(project, env);
    streams.addHistory(project, env, channel, position);
    response.setContentType("text/event-stream;charset=UTF-8");
    response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
    response.setHeader("X-Accel-Buffering", "no"); // proxies must pass events on at once

    Joined joined = channel.join(position, !upToDate);
    try {
      if (streams.isOpen()) { // it may have closed since enter()
        joined
            .connection()
            .run(response.getOutputStream(), joined.first(), settings.pingInterval(), maxAge());
      }
    } catch (IOException e) {
      // The app went away, or stopped reading for too long. It reconnects if it still can.
    } finally {
      channel.leave(joined.connection());
    }
  }

  /** Spread by a fifth, so that streams opened together don't all end together. */
  private Duration maxAge() {
    double factor = ThreadLocalRandom.current().nextDouble(0.8, 1.2);
    return Duration.ofMillis((long) (settings.maxAge().toMillis() * factor));
  }
}
