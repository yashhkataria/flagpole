import io.github.yashhkataria.flagpole.core.model.EvalContext;
import io.github.yashhkataria.flagpole.sdk.FlagPoleClient;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * SDK part of measure-server.sh, run against its server with 1,000 flags: memory per client, and the
 * time from sending a change to the SDK using it, at a 1 s poll.
 */
class MeasureSdk {

  static final int CLIENTS = 20;
  static final int CHANGES = 15;
  static final String FLAG = "flag-0500";

  public static void main(String[] args) throws Exception {
    String url = "http://127.0.0.1:" + args[0];
    open(url).close(); // loads the classes, so they aren't counted below

    long before = usedHeap();
    List<FlagPoleClient> clients = new ArrayList<>();
    for (int i = 0; i < CLIENTS; i++) {
      clients.add(open(url));
    }
    long perClient = (usedHeap() - before) / CLIENTS;
    System.out.printf("SDK heap with 1,000 flags: %.1f MB per client%n", perClient / 1048576.0);

    record Round(long start, CountDownLatch left) {}
    AtomicReference<Round> round = new AtomicReference<>();
    List<Double> ms = Collections.synchronizedList(new ArrayList<>());
    for (FlagPoleClient c : clients) {
      c.onFlagChange(
          FLAG,
          change -> {
            ms.add((System.nanoTime() - round.get().start()) / 1e6);
            round.get().left().countDown();
          });
    }
    HttpClient http = HttpClient.newHttpClient();
    for (int i = 0; i < CHANGES; i++) {
      Thread.sleep((long) (Math.random() * 300)); // not in step with the polls
      round.set(new Round(System.nanoTime(), new CountDownLatch(CLIENTS)));
      boolean on = i % 2 == 1; // the seed flag starts enabled
      var request =
          HttpRequest.newBuilder(
                  URI.create(
                      url + "/api/v1/projects/default/flags/" + FLAG + "/environments/dev/toggle"))
              .timeout(Duration.ofSeconds(5))
              .header("Content-Type", "application/json")
              .POST(BodyPublishers.ofString("{\"enabled\":" + on + "}"))
              .build();
      var response = http.send(request, BodyHandlers.ofString());
      if (response.statusCode() != 200 || !round.get().left().await(10, TimeUnit.SECONDS)) {
        throw new IllegalStateException("change " + i + " got lost: " + response.body());
      }
      for (FlagPoleClient c : clients) {
        if (c.boolVariation(FLAG, EvalContext.builder("yash").build(), !on) != on) {
          throw new IllegalStateException("a client has the wrong value after change " + i);
        }
      }
    }
    Collections.sort(ms);
    System.out.printf(
        "change to SDK, 1 s poll                    n=%5d  p50 %7.0f ms  p99 %7.0f ms  max %7.0f ms%n",
        ms.size(), ms.get(ms.size() / 2), ms.get((int) (ms.size() * 0.99)), ms.getLast());
    clients.forEach(FlagPoleClient::close);
  }

  static FlagPoleClient open(String url) {
    return FlagPoleClient.builder()
        .baseUrl(url)
        .project("default")
        .environment("dev")
        .pollInterval(Duration.ofSeconds(1))
        .build();
  }

  static long usedHeap() throws InterruptedException {
    for (int i = 0; i < 4; i++) {
      System.gc();
      Thread.sleep(50);
    }
    return Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
  }
}
