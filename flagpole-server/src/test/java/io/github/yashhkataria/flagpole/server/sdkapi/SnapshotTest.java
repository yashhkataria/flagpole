package io.github.yashhkataria.flagpole.server.sdkapi;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.yashhkataria.flagpole.server.store.ChangeEvents.Event;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

class SnapshotTest {

  private final Snapshot start = new Snapshot("d1", 5, new TreeMap<>(Map.of("aa", "1", "bb", "2")));

  @Test
  void appliesUpsertsAndDeletesInOrder() {
    Snapshot next =
        start.apply(
            List.of(new Event(6, "cc", "3"), new Event(7, "aa", null), new Event(8, "cc", "4")));
    assertThat(text(next)).isEqualTo("{\"db\":\"d1\",\"seq\":8,\"flags\":[2,4]}");
    assertThat(text(start)).isEqualTo("{\"db\":\"d1\",\"seq\":5,\"flags\":[1,2]}");
  }

  @Test
  void aGapMeansAFullReload() {
    assertThat(start.apply(List.of(new Event(7, "aa", "9")))).isNull();
    assertThat(start.apply(List.of(new Event(6, "aa", "9"), new Event(8, "aa", "9")))).isNull();
  }

  @Test
  void theEtagDependsOnTheContentNotOnlyTheNumber() {
    assertThat(start.etag())
        .isEqualTo(new Snapshot("d1", 5, new TreeMap<>(Map.of("aa", "1", "bb", "2"))).etag())
        .isNotEqualTo(new Snapshot("d1", 5, new TreeMap<>(Map.of("aa", "1", "bb", "3"))).etag());
  }

  private static String text(Snapshot s) {
    return new String(s.body(), StandardCharsets.UTF_8);
  }
}
