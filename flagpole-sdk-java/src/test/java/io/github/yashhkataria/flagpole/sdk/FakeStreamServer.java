package io.github.yashhkataria.flagpole.sdk;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;

/** A stream and a snapshot endpoint a test controls event by event. */
final class FakeStreamServer implements AutoCloseable {

  private static final String END = "END";

  /** The {@code Last-Event-ID} of each stream opened so far; "none" for none. */
  final List<String> positions = new CopyOnWriteArrayList<>();

  final List<String> received = new CopyOnWriteArrayList<>();
  final Set<String> headerNames = ConcurrentHashMap.newKeySet();
  volatile boolean streamsWork = true;
  volatile boolean pollsWork = true;
  volatile String snapshot = "{\"db\":\"d1\",\"seq\":0,\"flags\":[]}";
  volatile int polls;

  /** Sent at the start of every new stream. */
  volatile String greeting = "";

  private final HttpServer server;
  private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
  private volatile BlockingQueue<String> current = new LinkedBlockingQueue<>();

  FakeStreamServer() throws IOException {
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.setExecutor(threads);
    server.createContext("/", this::handle);
    server.start();
  }

  int port() {
    return server.getAddress().getPort();
  }

  /** Sends text on the newest stream. */
  void send(String text) {
    current.add(text);
  }

  void endStream() {
    current.add(END);
  }

  static String put(String db, long seq, String... flags) {
    return "event: put\nid: %s-%d\ndata: %s\n\n".formatted(db, seq, snapshot(db, seq, flags));
  }

  static String snapshot(String db, long seq, String... flags) {
    return "{\"db\":\"%s\",\"seq\":%d,\"flags\":[%s]}".formatted(db, seq, String.join(",", flags));
  }

  static String patch(String db, long seq, String flag) {
    return "event: patch\nid: %s-%d\ndata: %s\n\n".formatted(db, seq, flag);
  }

  private void handle(HttpExchange exchange) throws IOException {
    try (exchange) {
      headerNames.addAll(exchange.getRequestHeaders().keySet());
      received.add(
          exchange.getRequestMethod()
              + " "
              + exchange.getRequestURI()
              + " "
              + exchange.getRequestHeaders().entrySet()
              + new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
      boolean stream = exchange.getRequestURI().getPath().endsWith("/stream");
      if (stream ? !streamsWork : !pollsWork) {
        exchange.sendResponseHeaders(503, -1);
      } else if (stream) {
        stream(exchange);
      } else {
        polls++;
        byte[] body = snapshot.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(200, body.length);
        exchange.getResponseBody().write(body);
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  private void stream(HttpExchange exchange) throws IOException, InterruptedException {
    BlockingQueue<String> mine = new LinkedBlockingQueue<>();
    mine.add(": hello\n\n" + greeting);
    current = mine;
    String position = exchange.getRequestHeaders().getFirst("Last-Event-ID");
    exchange.getResponseHeaders().add("Content-Type", "text/event-stream;charset=UTF-8");
    exchange.sendResponseHeaders(200, 0);
    positions.add(position == null ? "none" : position);
    for (String text; !(text = mine.take()).equals(END); ) {
      exchange.getResponseBody().write(text.getBytes(StandardCharsets.UTF_8));
      exchange.getResponseBody().flush();
    }
  }

  @Override
  public void close() {
    server.stop(0);
    threads.shutdownNow();
  }
}
