package io.github.yashhkataria.flagpole.core.model;

import java.util.List;

/** What a rule or the fallthrough serves: one variation, or a percentage rollout. */
public sealed interface Serve {

  /** Serve one variation to everyone who gets here. */
  record ServeVariation(String variation) implements Serve {}

  /**
   * Split users by bucket (design section 6).
   *
   * @param rollout weights in thousandths of a percent, summing to {@link #TOTAL_WEIGHT}
   * @param bucketBy the string attribute to bucket by; null means {@link #DEFAULT_BUCKET_BY}
   */
  record ServeRollout(List<WeightedVariation> rollout, String bucketBy) implements Serve {
    public static final int TOTAL_WEIGHT = 100_000;
    public static final String DEFAULT_BUCKET_BY = EvalContext.USER_ID;

    public ServeRollout {
      rollout = Lists.copy(rollout);
    }

    /** {@code bucketBy}, or {@code userId} when it isn't set. */
    public String bucketByOrDefault() {
      return bucketBy == null ? DEFAULT_BUCKET_BY : bucketBy;
    }
  }
}
