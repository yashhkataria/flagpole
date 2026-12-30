package io.github.yashhkataria.flagpole.server.admin;

import static io.github.yashhkataria.flagpole.server.TestApi.json;
import static io.github.yashhkataria.flagpole.server.TestApi.serving;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.yashhkataria.flagpole.server.IntegrationTest;
import io.github.yashhkataria.flagpole.server.TestApi;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

@IntegrationTest
class ConcurrentWritesTest {

  private static final String DEV = "/flags/new-checkout/environments/dev";

  @Autowired TestApi api;
  @Autowired JdbcClient jdbc;
  @Autowired TransactionTemplate transaction;

  @Test
  void twoEditsOfTheSameVersionOneWins() throws Exception {
    String p = api.projectWithFlag();
    List<Integer> statuses =
        atOnce(
            2,
            i ->
                api.send(HttpMethod.PUT, p + DEV, serving(i == 0 ? "on" : "off"), 1)
                    .getResponse()
                    .getStatus());
    assertThat(statuses).containsExactlyInAnyOrder(200, 409);
    assertThat(api.get(p + "/flags/new-checkout/audit")).hasSize(2); // created, one edit
  }

  @Test
  void twentyWritersGetGapFreeNumbersInCommitOrder() throws Exception {
    String p = api.newProject();
    String project = p.substring(p.lastIndexOf('/') + 1);

    // A reader that keeps following the log, as a replica does. If a lower number ever committed
    // after a higher one, the reader would have moved past it and its list would have a gap.
    List<Long> seen = new ArrayList<>();
    CountDownLatch done = new CountDownLatch(1);
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      Future<?> reader =
          executor.submit(
              () -> {
                boolean last;
                do {
                  last = done.await(1, TimeUnit.MILLISECONDS);
                  seen.addAll(sequencesAfter(project, seen.isEmpty() ? 0 : seen.getLast()));
                } while (!last);
                return null;
              });
      List<Integer> statuses =
          atOnce(
              20,
              i -> {
                String flag = TestApi.CHECKOUT.replace("new-checkout", "flag-" + i);
                json(api.send(HttpMethod.POST, p + "/flags", flag, null));
                String dev = p + "/flags/flag-" + i + "/environments/dev";
                for (int version = 1; version <= 4; version++) {
                  json(
                      api.send(
                          HttpMethod.PUT, dev, serving(version % 2 == 1 ? "on" : "off"), version));
                }
                return 200;
              });
      done.countDown();
      reader.get(10, TimeUnit.SECONDS);
      assertThat(statuses).hasSize(20);
    }
    assertThat(seen).containsExactlyElementsOf(LongStream.rangeClosed(1, 100).boxed().toList());
  }

  @Test
  void aLockHeldTooLongIs503() {
    String p = api.projectWithFlag();
    String project = p.substring(p.lastIndexOf('/') + 1);
    int status =
        transaction.execute(
            tx -> {
              jdbc.sql("SELECT env_id FROM environments WHERE project_key = ? FOR UPDATE")
                  .param(project)
                  .query(String.class)
                  .list();
              try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
                return executor
                    .submit(
                        () ->
                            api.send(HttpMethod.PUT, p + DEV, serving("on"), 1)
                                .getResponse()
                                .getStatus())
                    .get(8, TimeUnit.SECONDS);
              } catch (Exception e) {
                throw new AssertionError(e);
              }
            });
    assertThat(status).isEqualTo(503);
  }

  private List<Long> sequencesAfter(String project, long seq) {
    return jdbc.sql(
            """
            SELECT seq FROM change_events
            WHERE project_key = ? AND env_id = 'dev' AND seq > ? ORDER BY seq
            """)
        .params(project, seq)
        .query(Long.class)
        .list();
  }

  private interface Task {
    int run(int index) throws Exception;
  }

  /** Runs the task {@code n} times, all released at the same moment. */
  private static List<Integer> atOnce(int n, Task task) throws Exception {
    CountDownLatch start = new CountDownLatch(1);
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      List<Future<Integer>> futures = new ArrayList<>();
      for (int i = 0; i < n; i++) {
        int index = i;
        Callable<Integer> call =
            () -> {
              start.await();
              return task.run(index);
            };
        futures.add(executor.submit(call));
      }
      start.countDown();
      List<Integer> results = new ArrayList<>();
      for (Future<Integer> f : futures) {
        results.add(f.get(30, TimeUnit.SECONDS));
      }
      return results;
    }
  }
}
