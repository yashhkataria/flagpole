package io.github.yashhkataria.flagpole.server.stream;

import java.io.IOException;
import java.io.OutputStream;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * One app's open stream. The request's own thread writes to it, from a small queue: an app that
 * stops reading blocks only that thread, and once its queue is full it is disconnected. It then
 * reconnects and gets what it missed, so nothing is lost.
 */
final class Connection {

  static final int MAX_WAITING = 256;

  private final BlockingQueue<Message> waiting = new ArrayBlockingQueue<>(MAX_WAITING);
  private volatile boolean closed;

  /** Queues a message; never waits. */
  void send(Message message) {
    if (!waiting.offer(message)) {
      close();
    }
  }

  /** Ends {@link #run} soon; the writer may be in the middle of a write. */
  void close() {
    closed = true;
    waiting.clear();
    waiting.offer(Message.PING); // wakes the writer if it is waiting for something to send
  }

  boolean isClosed() {
    return closed;
  }

  /**
   * Writes until the stream is closed, the app is gone (an IOException), or {@code maxAge} is over.
   *
   * @param first sent before anything from the queue
   */
  void run(OutputStream out, List<Message> first, Duration pingInterval, Duration maxAge)
      throws IOException, InterruptedException {
    long end = System.nanoTime() + maxAge.toNanos();
    Message.PING.writeTo(out); // the app sees at once that it is connected
    for (Message message : first) {
      message.writeTo(out);
    }
    out.flush();
    while (!closed) {
      long left = end - System.nanoTime();
      if (left <= 0) {
        return;
      }
      Message next = waiting.poll(Math.min(left, pingInterval.toNanos()), TimeUnit.NANOSECONDS);
      if (closed) {
        return;
      }
      (next == null ? Message.PING : next).writeTo(out);
      if (waiting.isEmpty()) {
        out.flush();
      }
    }
  }
}
