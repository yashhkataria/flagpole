package io.github.yashhkataria.flagpole.sdk;

import java.io.BufferedReader;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * One open stream of server-sent events. The server sends something at least every few seconds; if
 * nothing arrives for {@code maxSilence}, the connection is dead even if it looks open (a laptop
 * that slept, a network that dropped it silently), and reading fails.
 */
final class EventStream implements AutoCloseable {

  /** One event; {@code id} and {@code data} are never null. */
  record Event(String name, String id, String data) {}

  private final BufferedReader reader;
  private final InputStream body;
  private final Thread watchdog;
  private volatile long lastByteNanos = System.nanoTime();
  private volatile long lastByteMillis = System.currentTimeMillis();
  private volatile boolean silent;

  private EventStream(InputStream body, Duration maxSilence) {
    this.body = body;
    this.reader =
        new BufferedReader(new InputStreamReader(new Noting(body), StandardCharsets.UTF_8));
    this.watchdog =
        Thread.ofPlatform().name("flagpole-watchdog").daemon().start(() -> watch(maxSilence));
  }

  /**
   * Connects.
   *
   * @param lastEventId the last change already applied, to get only what came after; null for all
   * @throws IOException if there is no stream to be had
   */
  static EventStream open(
      HttpClient http, URI uri, String lastEventId, Duration timeout, Duration maxSilence)
      throws IOException, InterruptedException {
    // AUTH: send the SDK key here (Phase 5A).
    HttpRequest.Builder request =
        HttpRequest.newBuilder(uri).timeout(timeout).header("Accept", "text/event-stream");
    if (lastEventId != null) {
      request.header("Last-Event-ID", lastEventId);
    }
    CompletableFuture<HttpResponse<InputStream>> call =
        http.sendAsync(request.build(), BodyHandlers.ofInputStream());
    HttpResponse<InputStream> response;
    try {
      response = call.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
    } catch (TimeoutException e) {
      call.cancel(true);
      throw new IOException("no answer from " + uri + " within " + timeout, e);
    } catch (InterruptedException e) {
      call.cancel(true);
      throw e;
    } catch (ExecutionException e) {
      throw new IOException("can't reach " + uri + ": " + e.getCause(), e.getCause());
    }
    String type = response.headers().firstValue("Content-Type").orElse("");
    if (response.statusCode() != 200 || !type.startsWith("text/event-stream")) {
      response.body().close();
      throw new IOException("HTTP " + response.statusCode() + " (" + type + ") from " + uri);
    }
    return new EventStream(response.body(), maxSilence);
  }

  /** The next event, waiting for it; null when the server ended the stream. */
  Event next() throws IOException {
    String name = "message";
    String id = "";
    StringBuilder data = null;
    try {
      for (String line; (line = reader.readLine()) != null; ) {
        if (line.isEmpty()) {
          if (data != null) {
            return new Event(name, id, data.toString());
          }
          name = "message"; // the end of a comment, or of an event without data
          id = "";
        } else if (line.charAt(0) != ':') {
          int colon = line.indexOf(':');
          String field = colon < 0 ? line : line.substring(0, colon);
          String value = colon < 0 ? "" : line.substring(colon + 1);
          value = value.startsWith(" ") ? value.substring(1) : value;
          switch (field) {
            case "event" -> name = value;
            case "id" -> id = value;
            case "data" ->
                data = data == null ? new StringBuilder(value) : data.append('\n').append(value);
            default -> {} // the standard says to skip unknown fields
          }
        }
      }
      return null; // an event cut off in the middle doesn't count
    } catch (IOException e) {
      throw silent ? new IOException("nothing heard from the server for too long", e) : e;
    }
  }

  private void watch(Duration maxSilence) {
    long check = Math.max(1, Math.min(1_000, maxSilence.toMillis() / 4));
    try {
      while (true) {
        Thread.sleep(check);
        // While a computer sleeps only the wall clock goes on; when that is set back, only
        // nanoTime.
        long quiet =
            Math.max(
                (System.nanoTime() - lastByteNanos) / 1_000_000,
                System.currentTimeMillis() - lastByteMillis);
        if (quiet > maxSilence.toMillis()) {
          silent = true;
          closeBody();
          return;
        }
      }
    } catch (InterruptedException e) {
      // closed
    }
  }

  private void closeBody() {
    try {
      body.close(); // also wakes a thread that is reading
    } catch (IOException e) {
      // it is gone either way
    }
  }

  @Override
  public void close() {
    watchdog.interrupt();
    closeBody();
  }

  /** Notes when bytes arrive, so a large event that takes long to download isn't "silence". */
  private final class Noting extends FilterInputStream {
    Noting(InputStream in) {
      super(in);
    }

    @Override
    public int read() throws IOException {
      return noted(super.read());
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
      return noted(super.read(b, off, len));
    }

    private int noted(int result) {
      lastByteNanos = System.nanoTime();
      lastByteMillis = System.currentTimeMillis();
      return result;
    }
  }
}
