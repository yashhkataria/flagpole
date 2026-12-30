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
 * SDK part of measure-server.sh, run against its two servers with 1,000 flags: memory per client, and
 * the time from sending a change until the SDK uses it (so it includes saving).
 */
class MeasureSdk {

  static final String FLAG = "flag-0500";

  static boolean on = true; // the seed flag starts enabled

  record Round(long start, CountDownLatch left) {}

  public static void main(String[] args) throws Exception {
    String a = "http://127.0.0.1:" + args[0];
    String b = "http://127.0.0.1:" + args[1];
    open(a, true).close(); // loads the classes, so they aren't counted below
    delay("  (warm-up)", a, a, true, 1, 100);

    long before = usedHeap();
    List<FlagPoleClient> clients = new ArrayList<>();
    for (int i = 0; i < 20; i++) {
      clients.add(open(a, true));
    }
    System.out.printf(
        "SDK heap with 1,000 flags: %.1f MB per client%n",
        (usedHeap() - before) / 20 / 1048576.0);
    clients.forEach(FlagPoleClient::close);

    delay("change to SDK, 1 s poll, 20 apps", a, a, false, 20, 12);
    delay("change to SDK, stream, 1 app", a, a, true, 1, 300);
    delay("change to SDK, stream, 100 apps", a, a, true, 100, 60);
    delay("  ... saved on the other server", a, b, true, 100, 60);
  }

  /** Saves on {@code saveAt} while the apps are connected to {@code appsAt}. */
  static void delay(
      String name, String appsAt, String saveAt, boolean streaming, int apps, int changes)
      throws Exception {
    AtomicReference<Round> round = new AtomicReference<>();
    List<Double> ms = Collections.synchronizedList(new ArrayList<>());
    List<FlagPoleClient> clients = new ArrayList<>();
    for (int i = 0; i < apps; i++) {
      FlagPoleClient c = open(appsAt, streaming);
      c.onFlagChange(
          FLAG,
          change -> {
            ms.add((System.nanoTime() - round.get().start()) / 1e6);
            round.get().left().countDown();
          });
      clients.add(c);
    }
    try (HttpClient http = HttpClient.newHttpClient()) {
      for (int i = 0; i < changes; i++) {
        Thread.sleep((long) (Math.random() * (streaming ? 10 : 300)));
        on = !on;
        round.set(new Round(System.nanoTime(), new CountDownLatch(apps)));
        var request =
            HttpRequest.newBuilder(
                    URI.create(
                        saveAt
                            + "/api/v1/projects/default/flags/"
                            + FLAG
                            + "/environments/dev/toggle"))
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
            throw new IllegalStateException("an app has the wrong value after change " + i);
          }
        }
      }
    }
    clients.forEach(FlagPoleClient::close);
    if (name.contains("warm-up")) {
      return;
    }
    Collections.sort(ms);
    System.out.printf(
        "%-42s n=%5d  p50 %7.1f ms  p99 %7.1f ms  max %7.1f ms%n",
        name, ms.size(), ms.get(ms.size() / 2), ms.get((int) (ms.size() * 0.99)), ms.getLast());
  }

  static FlagPoleClient open(String url, boolean streaming) {
    return FlagPoleClient.builder()
        .baseUrl(url)
        .project("default")
        .environment("dev")
        .streaming(streaming)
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
