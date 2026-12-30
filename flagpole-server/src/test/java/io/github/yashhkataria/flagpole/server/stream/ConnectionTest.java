package io.github.yashhkataria.flagpole.server.stream;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(10)
class ConnectionTest {

  private static final Duration LONG = Duration.ofMinutes(1);

  private static Message message(String text) {
    return new Message(text.getBytes(StandardCharsets.UTF_8), new byte[0]);
  }

  @Test
  void anAppThatFallsTooFarBehindIsDisconnectedAndSendingNeverWaits() throws Exception {
    Connection connection = new Connection();
    var writing = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    OutputStream frozen =
        new OutputStream() {
          @Override
          public void write(int b) {
            writing.countDown();
            try {
              release.await();
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
            }
          }
        };
    Thread writer =
        Thread.ofVirtual()
            .start(
                () -> {
                  try {
                    connection.run(frozen, List.of(), LONG, LONG);
                  } catch (Exception e) {
                    throw new AssertionError(e);
                  }
                });
    writing.await();
    for (int i = 0; i < Connection.MAX_WAITING; i++) {
      connection.send(message("x"));
    }
    assertThat(connection.isClosed()).as("still within its limit").isFalse();
    connection.send(message("one too many"));
    assertThat(connection.isClosed()).isTrue();
    release.countDown();
    assertThat(writer.join(Duration.ofSeconds(5))).as("its thread ends").isTrue();
  }

  @Test
  void anIdleStreamShowsItIsAliveAndEndsAtItsAge() throws Exception {
    var out = new ByteArrayOutputStream();
    new Connection()
        .run(out, List.of(message("first")), Duration.ofMillis(20), Duration.ofMillis(110));
    assertThat(out.toString(StandardCharsets.UTF_8))
        .startsWith(": ping\n\nfirst\n\n: ping\n\n: ping\n\n");
  }

  @Test
  void closingWakesAWriterThatHasNothingToSend() throws Exception {
    Connection connection = new Connection();
    Thread closer =
        Thread.ofVirtual()
            .start(
                () -> {
                  try {
                    Thread.sleep(50);
                  } catch (InterruptedException e) {
                    return;
                  }
                  connection.close();
                });
    long start = System.nanoTime();
    connection.run(new ByteArrayOutputStream(), List.of(), LONG, LONG);
    assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
    closer.join();
  }
}
