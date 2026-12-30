package io.github.yashhkataria.flagpole.sdk;

import io.github.yashhkataria.flagpole.json.FlagJson;
import io.github.yashhkataria.flagpole.json.SdkSnapshot;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Downloads snapshots, remembering the last ETag. Used by one thread at a time. */
final class Fetcher implements AutoCloseable {

  private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(3);

  private final HttpClient http =
      HttpClient.newBuilder()
          .version(HttpClient.Version.HTTP_1_1)
          .connectTimeout(CONNECT_TIMEOUT)
          .build();
  private final URI uri;
  private final Duration timeout;
  private String etag;

  Fetcher(URI uri, Duration timeout) {
    this.uri = uri;
    this.timeout = timeout;
  }

  /** The environment's flags, or empty if they haven't changed since the last call. */
  Optional<SdkSnapshot> fetch() throws IOException, InterruptedException {
    // AUTH: send the SDK key here (Phase 5A).
    HttpRequest.Builder request =
        HttpRequest.newBuilder(uri).timeout(timeout).header("Accept", "application/json");
    if (etag != null) {
      request.header("If-None-Match", etag);
    }
    HttpResponse<byte[]> response = send(request.build());
    if (response.statusCode() == 304) {
      return Optional.empty();
    }
    if (response.statusCode() != 200) {
      throw new IOException("HTTP " + response.statusCode() + " from " + uri);
    }
    SdkSnapshot snapshot = FlagJson.readSnapshot(response.body());
    etag = response.headers().firstValue("ETag").orElse(null); // only once it was readable
    return Optional.of(snapshot);
  }

  /**
   * Sends with a limit on the whole exchange. The request's own timeout stops counting when the
   * response headers arrive (before JDK 26), so a server that hangs mid-body would hang us too.
   */
  private HttpResponse<byte[]> send(HttpRequest request) throws IOException, InterruptedException {
    CompletableFuture<HttpResponse<byte[]>> call =
        http.sendAsync(request, BodyHandlers.ofByteArray());
    try {
      return call.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
    } catch (TimeoutException e) {
      throw new IOException("no complete answer from " + uri + " within " + timeout, e);
    } catch (ExecutionException e) {
      throw new IOException("can't reach " + uri + ": " + e.getCause(), e.getCause());
    } finally {
      call.cancel(true); // frees the connection; does nothing once the call is done
    }
  }

  @Override
  public void close() {
    http.shutdownNow();
  }
}
