package io.github.yashhkataria.flagpole.server.stream;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/** A stream read byte by byte, to see exactly what the server sends (and to stop reading). */
final class RawStream implements AutoCloseable {

  final Socket socket;
  final String status;
  private final BufferedReader in;

  RawStream(int port, String project, String lastEventId) throws IOException {
    socket = new Socket(InetAddress.getLoopbackAddress(), port);
    socket.setSoTimeout(5_000);
    String request =
        "GET /sdk/v1/projects/"
            + project
            + "/environments/dev/stream HTTP/1.1\r\nHost: x\r\nAccept: text/event-stream\r\n"
            + (lastEventId == null ? "" : "Last-Event-ID: " + lastEventId + "\r\n")
            + "\r\n";
    socket.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
    in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
    status = in.readLine();
  }

  /** The next event as {@code name id}; comments and the chunk sizes between lines are skipped. */
  String next() throws IOException {
    String name = null;
    String id = null;
    for (String line; (line = in.readLine()) != null; ) {
      if (line.startsWith("event: ")) {
        name = line.substring(7);
      } else if (line.startsWith("id: ")) {
        id = line.substring(4);
      } else if (line.startsWith("data: ")) {
        return name + " " + id;
      }
    }
    return null;
  }

  @Override
  public void close() throws IOException {
    socket.close();
  }
}
