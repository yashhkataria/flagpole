package io.github.yashhkataria.flagpole.sdk;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/** A snapshot endpoint that can misbehave in every way a real one might. */
final class FakeServer implements AutoCloseable {

  enum Mode {
    OK,
    ERROR_500,
    NOT_JSON,
    NOT_A_SNAPSHOT,
    /** Sends the headers and half the body, then nothing. */
    HANGS_MID_BODY
  }

  final AtomicInteger requests = new AtomicInteger();
  final AtomicInteger notModified = new AtomicInteger();
  volatile Mode mode = Mode.OK;
  volatile String path;

  /** Everything received: request line, headers and body of each request. */
  final List<String> received = new CopyOnWriteArrayList<>();

  final Set<String> headerNames = ConcurrentHashMap.newKeySet();

  private final HttpServer server;
  private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
  private final CountDownLatch closed = new CountDownLatch(1);
  private volatile String body;

  FakeServer(String... flags) throws IOException {
    this(0, flags);
  }

  FakeServer(int port, String... flags) throws IOException {
    flags(flags);
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 0);
    server.setExecutor(threads);
    server.createContext("/", this::handle);
    server.start();
  }

  void flags(String... flags) {
    body = "{\"seq\":1,\"flags\":[" + String.join(",", flags) + "]}";
  }

  int port() {
    return server.getAddress().getPort();
  }

  private void handle(HttpExchange exchange) throws IOException {
    try (exchange) {
      requests.incrementAndGet();
      path = exchange.getRequestURI().getRawPath();
      headerNames.addAll(exchange.getRequestHeaders().keySet());
      received.add(
          exchange.getRequestMethod()
              + " "
              + exchange.getRequestURI()
              + " "
              + exchange.getRequestHeaders().entrySet()
              + new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
      String current = body;
      String etag = "\"" + Integer.toHexString(current.hashCode()) + "\"";
      switch (mode) {
        case ERROR_500 -> exchange.sendResponseHeaders(500, -1);
        case NOT_JSON -> send(exchange, "<html>login</html>", null);
        case NOT_A_SNAPSHOT -> send(exchange, "{}", null);
        case HANGS_MID_BODY -> {
          exchange.sendResponseHeaders(200, 1_000);
          exchange.getResponseBody().write('{');
          exchange.getResponseBody().flush();
          closed.await();
        }
        case OK -> {
          if (etag.equals(exchange.getRequestHeaders().getFirst("If-None-Match"))) {
            notModified.incrementAndGet();
            exchange.sendResponseHeaders(304, -1);
          } else {
            send(exchange, current, etag);
          }
        }
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  private static void send(HttpExchange exchange, String text, String etag) throws IOException {
    byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
    if (etag != null) {
      exchange.getResponseHeaders().add("ETag", etag);
    }
    exchange.sendResponseHeaders(200, bytes.length);
    exchange.getResponseBody().write(bytes);
  }

  @Override
  public void close() {
    closed.countDown();
    server.stop(0);
    threads.shutdownNow();
  }
}
