package io.github.yashhkataria.flagpole.core.bucket;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import io.github.yashhkataria.flagpole.core.model.WeightedVariation;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** The bucketing properties in design section 6, one test each. */
class BucketerTest {

  private static final int USERS = 100_000;

  /** Deterministic "random" user ids, so a failure can be reproduced. */
  private static List<String> userIds(long seed) {
    Random random = new Random(seed);
    List<String> ids = new ArrayList<>(USERS);
    for (int i = 0; i < USERS; i++) {
      ids.add(new UUID(random.nextLong(), random.nextLong()).toString());
    }
    return ids;
  }

  @Test
  void bucketIsInRange() {
    for (String id : userIds(1).subList(0, 10_000)) {
      assertThat(Bucketer.bucket("f", "s", id)).isBetween(0, Bucketer.BUCKETS - 1);
    }
  }

  @Test
  void sticky() {
    for (String id : userIds(2).subList(0, 1_000)) {
      int first = Bucketer.bucket("calc-multiply", "s4lt", id);
      for (int i = 0; i < 5; i++) {
        assertThat(Bucketer.bucket("calc-multiply", "s4lt", id)).isEqualTo(first);
      }
    }
  }

  @Test
  void independentAcrossFlags() {
    // Users in the first 10% of flag A should land in flag B's first 10% about 10% of the time,
    // not 100% (which is what hashing the user id alone would give).
    List<String> ids = userIds(3);
    int inA = 0;
    int inBoth = 0;
    for (String id : ids) {
      if (Bucketer.bucket("flag-a", "salt-a", id) < 10_000) {
        inA++;
        if (Bucketer.bucket("flag-b", "salt-b", id) < 10_000) {
          inBoth++;
        }
      }
    }
    assertThat((double) inBoth / inA).isCloseTo(0.10, within(0.01));
  }

  @Test
  void saltChangesBuckets() {
    List<String> ids = userIds(4).subList(0, 1_000);
    long same =
        ids.stream()
            .filter(id -> Bucketer.bucket("f", "salt-1", id) == Bucketer.bucket("f", "salt-2", id))
            .count();
    assertThat(same).isLessThan(5);
  }

  @ParameterizedTest(name = "on {0}% -> {1}%")
  @CsvSource({"1, 5", "10, 20", "20, 50", "50, 100", "0, 1"})
  void monotonicRampKeepsEveryoneWhoHadOn(int fromPercent, int toPercent) {
    // Stored in variation order (off, on), as the dashboard keeps it.
    List<WeightedVariation> before = offOn(fromPercent * 1000);
    List<WeightedVariation> after = offOn(toPercent * 1000);
    Set<String> hadOn = new HashSet<>();
    int gotOnAfter = 0;
    for (String id : userIds(5)) {
      int bucket = Bucketer.bucket("ramp", "s", id);
      boolean onBefore = before.get(Bucketer.pick(before, bucket)).variation().equals("on");
      boolean onAfter = after.get(Bucketer.pick(after, bucket)).variation().equals("on");
      if (onBefore) {
        hadOn.add(id);
        assertThat(onAfter).as("user %s lost 'on' when the ramp went up", id).isTrue();
      }
      if (onAfter) {
        gotOnAfter++;
      }
    }
    assertThat(gotOnAfter).isGreaterThanOrEqualTo(hadOn.size());
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource(
      delimiter = '|',
      value = {
        "50/50 | 50000,50000",
        "20/80 | 20000,80000",
        "1/99 | 1000,99000",
        "three-way | 33334,33333,33333",
        "five-way | 10000,20000,30000,25000,15000"
      })
  void distributionWithinHalfAPoint(String name, String weights) {
    List<WeightedVariation> rollout = new ArrayList<>();
    String[] parts = weights.split(",");
    for (int i = 0; i < parts.length; i++) {
      rollout.add(new WeightedVariation("v" + i, Integer.parseInt(parts[i])));
    }
    int[] counts = new int[rollout.size()];
    for (String id : userIds(6)) {
      counts[Bucketer.pick(rollout, Bucketer.bucket("dist-" + name, "s", id))]++;
    }
    for (int i = 0; i < counts.length; i++) {
      double sharePercent = 100.0 * counts[i] / USERS;
      double weightPercent = rollout.get(i).weight() / 1000.0;
      assertThat(sharePercent).as("variation v%d", i).isCloseTo(weightPercent, within(0.5));
    }
  }

  @ParameterizedTest(name = "bucket {0} -> index {1}")
  @CsvSource({"0, 0", "19999, 0", "20000, 1", "99999, 1"})
  void pickUsesCumulativeWeightsInStoredOrder(int bucket, int index) {
    List<WeightedVariation> rollout =
        List.of(new WeightedVariation("on", 20_000), new WeightedVariation("off", 80_000));
    assertThat(Bucketer.pick(rollout, bucket)).isEqualTo(index);
  }

  @Test
  void pickSkipsZeroWeightAndReportsUncoveredBuckets() {
    List<WeightedVariation> rollout =
        List.of(new WeightedVariation("a", 0), new WeightedVariation("b", 100_000));
    assertThat(Bucketer.pick(rollout, 0)).isEqualTo(1);
    assertThat(Bucketer.pick(List.of(new WeightedVariation("a", 10)), 50)).isEqualTo(-1);
  }

  private static List<WeightedVariation> offOn(int onWeight) {
    return List.of(
        new WeightedVariation("off", 100_000 - onWeight), new WeightedVariation("on", onWeight));
  }
}
