package io.github.yashhkataria.flagpole.core.eval;

import io.github.yashhkataria.flagpole.core.bucket.Bucketer;
import io.github.yashhkataria.flagpole.core.model.Condition;
import io.github.yashhkataria.flagpole.core.model.EnvironmentConfig;
import io.github.yashhkataria.flagpole.core.model.EvaluationResult;
import io.github.yashhkataria.flagpole.core.model.Flag;
import io.github.yashhkataria.flagpole.core.model.Reason;
import io.github.yashhkataria.flagpole.core.model.Rule;
import io.github.yashhkataria.flagpole.core.model.Serve;
import io.github.yashhkataria.flagpole.core.model.Serve.ServeRollout;
import io.github.yashhkataria.flagpole.core.model.Serve.ServeVariation;
import io.github.yashhkataria.flagpole.core.model.WeightedVariation;
import io.github.yashhkataria.flagpole.core.validate.ValidationError;
import io.github.yashhkataria.flagpole.core.validate.Validator;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A flag and one environment's configuration, made ready for fast evaluation (design section 4):
 * built once when the flag changes, then only read, so it is safe to share between threads. Every
 * result that doesn't depend on the user is built here, so the common paths allocate nothing.
 */
public final class PreparedFlag {

  private final Flag flag;
  private final EnvironmentConfig config;
  private final List<ValidationError> errors;

  // Set only for a valid, non-archived flag.
  private final EvaluationResult offResult;
  private final Map<String, EvaluationResult> targetResults;
  private final List<PreparedRule> rules;
  private final PreparedServe fallthrough;

  private PreparedFlag(
      Flag flag,
      EnvironmentConfig config,
      List<ValidationError> errors,
      EvaluationResult offResult,
      Map<String, EvaluationResult> targetResults,
      List<PreparedRule> rules,
      PreparedServe fallthrough) {
    this.flag = flag;
    this.config = config;
    this.errors = errors;
    this.offResult = offResult;
    this.targetResults = targetResults;
    this.rules = rules;
    this.fallthrough = fallthrough;
  }

  /**
   * Prepares a flag for one environment. Never throws: a flag that fails validation is still
   * returned, and evaluates to the caller's default with {@code ERROR MALFORMED_FLAG}.
   */
  public static PreparedFlag prepare(Flag flag, EnvironmentConfig config) {
    if (flag == null || flag.archived()) {
      return new PreparedFlag(flag, config, List.of(), null, Map.of(), List.of(), null);
    }
    try {
      List<ValidationError> errors = new ArrayList<>(Validator.validate(flag));
      errors.addAll(Validator.validate(flag, config));
      return errors.isEmpty() ? build(flag, config) : malformed(flag, config, errors);
    } catch (RuntimeException e) {
      // Validation should make this unreachable; if it isn't, evaluation still never throws.
      return malformed(flag, config, List.of(new ValidationError("", "can't prepare: " + e)));
    }
  }

  /**
   * A flag its reader couldn't understand: evaluates to the caller's default with {@code ERROR
   * MALFORMED_FLAG}.
   *
   * @param errors what was wrong; not empty
   */
  public static PreparedFlag unusable(
      Flag flag, EnvironmentConfig config, List<ValidationError> errors) {
    return malformed(flag, config, errors);
  }

  private static PreparedFlag malformed(
      Flag flag, EnvironmentConfig config, List<ValidationError> errors) {
    return new PreparedFlag(flag, config, List.copyOf(errors), null, Map.of(), List.of(), null);
  }

  private static PreparedFlag build(Flag flag, EnvironmentConfig config) {
    EvaluationResult off = result(flag, config, config.offVariation(), Reason.OFF);

    Map<String, EvaluationResult> targets = new HashMap<>();
    for (var entry : config.targets().entrySet()) {
      EvaluationResult r = result(flag, config, entry.getKey(), Reason.TARGET_MATCH);
      for (String user : entry.getValue()) {
        targets.put(user, r);
      }
    }

    List<PreparedRule> rules = new ArrayList<>();
    for (int i = 0; i < config.rules().size(); i++) {
      Rule rule = config.rules().get(i);
      List<PreparedCondition> conditions = new ArrayList<>();
      for (Condition c : rule.conditions()) {
        conditions.add(new PreparedCondition(c.attribute(), c.negate(), ConditionMatcher.of(c)));
      }
      Reason reason = new Reason.RuleMatch(rule.id(), i);
      rules.add(
          new PreparedRule(
              conditions.toArray(PreparedCondition[]::new),
              serve(flag, config, rule.serve(), reason)));
    }

    return new PreparedFlag(
        flag,
        config,
        List.of(),
        off,
        Map.copyOf(targets),
        List.copyOf(rules),
        serve(flag, config, config.fallthrough(), Reason.FALLTHROUGH));
  }

  private static PreparedServe serve(
      Flag flag, EnvironmentConfig config, Serve serve, Reason reason) {
    return switch (serve) {
      case ServeVariation(String variation) ->
          new PreparedServe.Fixed(result(flag, config, variation, reason));
      case ServeRollout rollout -> {
        List<WeightedVariation> weights = rollout.rollout();
        int[] cumulative = new int[weights.size()];
        EvaluationResult[] results = new EvaluationResult[weights.size()];
        int sum = 0;
        for (int i = 0; i < weights.size(); i++) {
          sum += weights.get(i).weight();
          cumulative[i] = sum;
          results[i] = result(flag, config, weights.get(i).variation(), reason);
        }
        yield new PreparedServe.Rollout(
            Bucketer.hashInput(flag.key(), flag.salt(), ""),
            rollout.bucketByOrDefault(),
            cumulative,
            results);
      }
    };
  }

  private static EvaluationResult result(
      Flag flag, EnvironmentConfig config, String variationKey, Reason reason) {
    return new EvaluationResult(
        flag.variation(variationKey).value(),
        variationKey,
        reason,
        flag.version(),
        config.version());
  }

  /** The flag as given; null if there was none. */
  public Flag flag() {
    return flag;
  }

  public EnvironmentConfig config() {
    return config;
  }

  /** The flag's version, or 0 if there is no flag. */
  public int flagVersion() {
    return flag == null ? 0 : flag.version();
  }

  /** The configuration's version, or 0 if there is none. */
  public int configVersion() {
    return config == null ? 0 : config.version();
  }

  /** Why the flag can't be evaluated; empty for a valid flag. */
  public List<ValidationError> errors() {
    return errors;
  }

  /** True when there is no flag to evaluate, or it is archived. */
  public boolean isMissing() {
    return flag == null || flag.archived();
  }

  public boolean isMalformed() {
    return !errors.isEmpty();
  }

  boolean enabled() {
    return config.enabled();
  }

  EvaluationResult offResult() {
    return offResult;
  }

  EvaluationResult targetResult(String userId) {
    return userId == null ? null : targetResults.get(userId);
  }

  List<PreparedRule> rules() {
    return rules;
  }

  PreparedServe fallthrough() {
    return fallthrough;
  }

  record PreparedCondition(String attribute, boolean negate, ConditionMatcher matcher) {}

  record PreparedRule(PreparedCondition[] conditions, PreparedServe serve) {}

  /** A rule's or the fallthrough's serve, with its results built ahead of time. */
  sealed interface PreparedServe {

    /** Always the same variation. */
    record Fixed(EvaluationResult result) implements PreparedServe {}

    /**
     * A percentage rollout.
     *
     * @param hashPrefix {@code flagKey:salt:}, to which the bucketBy value is appended
     * @param cumulative running sums of the weights, in stored order
     */
    record Rollout(String hashPrefix, String bucketBy, int[] cumulative, EvaluationResult[] results)
        implements PreparedServe {}
  }
}
