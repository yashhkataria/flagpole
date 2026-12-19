package io.github.yashhkataria.flagpole.core.eval;

import io.github.yashhkataria.flagpole.core.bucket.Bucketer;
import io.github.yashhkataria.flagpole.core.eval.ConditionMatcher.Outcome;
import io.github.yashhkataria.flagpole.core.eval.PreparedFlag.PreparedCondition;
import io.github.yashhkataria.flagpole.core.eval.PreparedFlag.PreparedRule;
import io.github.yashhkataria.flagpole.core.eval.PreparedFlag.PreparedServe;
import io.github.yashhkataria.flagpole.core.model.AttributeValue;
import io.github.yashhkataria.flagpole.core.model.AttributeValue.StringAttr;
import io.github.yashhkataria.flagpole.core.model.EnvironmentConfig;
import io.github.yashhkataria.flagpole.core.model.ErrorKind;
import io.github.yashhkataria.flagpole.core.model.EvalContext;
import io.github.yashhkataria.flagpole.core.model.EvaluationResult;
import io.github.yashhkataria.flagpole.core.model.Flag;
import io.github.yashhkataria.flagpole.core.model.FlagValue;
import io.github.yashhkataria.flagpole.core.model.Reason;

/**
 * Evaluates a flag for a context, following design section 4 step by step. Never throws: anything
 * unexpected returns the caller's default with a reason that says why.
 */
public final class Evaluator {

  private Evaluator() {}

  /**
   * Prepares and evaluates in one call: for tests and one-off checks such as the dashboard's "try
   * it". Applications should keep a {@link PreparedFlag} and call {@link #evaluate(PreparedFlag,
   * EvalContext, FlagValue)}.
   */
  public static EvaluationResult evaluate(
      Flag flag, EnvironmentConfig config, EvalContext context, FlagValue defaultValue) {
    return evaluate(PreparedFlag.prepare(flag, config), context, defaultValue);
  }

  /**
   * What {@code context} gets for this flag.
   *
   * @param defaultValue returned when the flag can't answer; its type is the type the caller
   *     expects (a null default accepts any type)
   */
  public static EvaluationResult evaluate(
      PreparedFlag flag, EvalContext context, FlagValue defaultValue) {
    try {
      return evaluateUnchecked(flag, context == null ? EvalContext.EMPTY : context, defaultValue);
    } catch (RuntimeException e) {
      // Unreachable for a validated flag; the promise is that evaluation never throws.
      return error(defaultValue, ErrorKind.MALFORMED_FLAG, flag);
    }
  }

  private static EvaluationResult evaluateUnchecked(
      PreparedFlag flag, EvalContext context, FlagValue defaultValue) {
    // 1. Missing or archived.
    if (flag == null || flag.isMissing()) {
      return new EvaluationResult(defaultValue, null, Reason.FLAG_NOT_FOUND, 0, 0);
    }
    // 2. Failed validation.
    if (flag.isMalformed()) {
      return error(defaultValue, ErrorKind.MALFORMED_FLAG, flag);
    }
    EvaluationResult result = decide(flag, context);
    // 7. Rollout without a usable bucket key.
    if (result == null) {
      return error(defaultValue, ErrorKind.MISSING_BUCKET_KEY, flag);
    }
    // 8. Wrong type for the caller.
    if (defaultValue != null && !defaultValue.typeName().equals(result.value().typeName())) {
      return error(defaultValue, ErrorKind.WRONG_TYPE, flag);
    }
    return result;
  }

  /** Steps 3 to 6; null means a rollout had no usable bucket key. */
  private static EvaluationResult decide(PreparedFlag flag, EvalContext context) {
    if (!flag.enabled()) {
      return flag.offResult();
    }
    EvaluationResult target = flag.targetResult(context.userId());
    if (target != null) {
      return target;
    }
    for (PreparedRule rule : flag.rules()) {
      if (matches(rule, context)) {
        return serve(rule.serve(), context);
      }
    }
    return serve(flag.fallthrough(), context);
  }

  private static boolean matches(PreparedRule rule, EvalContext context) {
    for (PreparedCondition c : rule.conditions()) {
      AttributeValue value = context.attribute(c.attribute());
      if (value == null) {
        return false; // missing: false, and negate doesn't change that
      }
      Outcome outcome = c.matcher().test(value);
      if (outcome == Outcome.INAPPLICABLE) {
        return false; // wrong type: same as missing
      }
      if ((outcome == Outcome.MATCH) == c.negate()) {
        return false;
      }
    }
    return true;
  }

  private static EvaluationResult serve(PreparedServe serve, EvalContext context) {
    return switch (serve) {
      case PreparedServe.Fixed(EvaluationResult result) -> result;
      case PreparedServe.Rollout rollout -> {
        if (!(context.attribute(rollout.bucketBy()) instanceof StringAttr(String key))) {
          yield null;
        }
        int bucket = Bucketer.bucketOf(rollout.hashPrefix() + key);
        int[] cumulative = rollout.cumulative();
        for (int i = 0; i < cumulative.length; i++) {
          if (bucket < cumulative[i]) {
            yield rollout.results()[i];
          }
        }
        yield null; // weights below 100%: impossible after validation
      }
    };
  }

  private static EvaluationResult error(FlagValue defaultValue, ErrorKind kind, PreparedFlag f) {
    int flagVersion = f == null || f.flag() == null ? 0 : f.flag().version();
    int configVersion = f == null || f.config() == null ? 0 : f.config().version();
    return new EvaluationResult(
        defaultValue, null, new Reason.Error(kind), flagVersion, configVersion);
  }
}
