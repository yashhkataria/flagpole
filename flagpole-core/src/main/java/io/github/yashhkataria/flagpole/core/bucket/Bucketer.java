package io.github.yashhkataria.flagpole.core.bucket;

import io.github.yashhkataria.flagpole.core.model.Serve.ServeRollout;
import io.github.yashhkataria.flagpole.core.model.WeightedVariation;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Sticky percentage rollouts (design section 6): {@code bucket = murmur3(flagKey:salt:value) %
 * 100000}; walking the rollout in stored order, the first variation whose cumulative weight exceeds
 * the bucket is served.
 */
public final class Bucketer {

  /** Buckets run from 0 to {@code BUCKETS - 1}; one bucket is a thousandth of a percent. */
  public static final int BUCKETS = ServeRollout.TOTAL_WEIGHT;

  private Bucketer() {}

  /** The text that is hashed: {@code flagKey + ":" + salt + ":" + value}. */
  public static String hashInput(String flagKey, String salt, String bucketByValue) {
    return flagKey + ":" + salt + ":" + bucketByValue;
  }

  /** The bucket (0..99999) for this flag, salt and bucketBy value. */
  public static int bucket(String flagKey, String salt, String bucketByValue) {
    return bucketOf(hashInput(flagKey, salt, bucketByValue));
  }

  /** The bucket (0..99999) for an already-built {@link #hashInput}. */
  public static int bucketOf(String hashInput) {
    byte[] input = hashInput.getBytes(StandardCharsets.UTF_8);
    return (int) (MurmurHash3.hash32Unsigned(input, 0) % BUCKETS);
  }

  /**
   * The index into {@code rollout} for {@code bucket}, or -1 if the weights don't cover it (only
   * possible for a rollout that failed validation).
   */
  public static int pick(List<WeightedVariation> rollout, int bucket) {
    int cumulative = 0;
    for (int i = 0; i < rollout.size(); i++) {
      cumulative += rollout.get(i).weight();
      if (bucket < cumulative) {
        return i;
      }
    }
    return -1;
  }
}
