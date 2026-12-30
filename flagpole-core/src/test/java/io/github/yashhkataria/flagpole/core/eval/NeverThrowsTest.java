package io.github.yashhkataria.flagpole.core.eval;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.yashhkataria.flagpole.core.model.Condition;
import io.github.yashhkataria.flagpole.core.model.EnvironmentConfig;
import io.github.yashhkataria.flagpole.core.model.EvalContext;
import io.github.yashhkataria.flagpole.core.model.EvaluationResult;
import io.github.yashhkataria.flagpole.core.model.Flag;
import io.github.yashhkataria.flagpole.core.model.FlagValue.BoolValue;
import io.github.yashhkataria.flagpole.core.model.FlagValue.StringValue;
import io.github.yashhkataria.flagpole.core.model.Rule;
import io.github.yashhkataria.flagpole.core.model.Serve;
import io.github.yashhkataria.flagpole.core.model.Serve.ServeRollout;
import io.github.yashhkataria.flagpole.core.model.Serve.ServeVariation;
import io.github.yashhkataria.flagpole.core.model.Variation;
import io.github.yashhkataria.flagpole.core.model.WeightedVariation;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Random, mostly broken flags and contexts: evaluation must always return a result, never throw
 * (design section 4). Seeded, so a failure can be reproduced.
 */
class NeverThrowsTest {

  private static final String[] WORDS = {
    null,
    "",
    " ",
    "on",
    "off",
    "a",
    "x-y",
    "android",
    "5.0.0",
    "v1",
    "1e3",
    "NaN",
    "-0",
    "91",
    "userId",
    "location",
    "country",
    "regex",
    "in",
    "semverGte",
    "withinRadiusKm",
    "lt",
    "🙂"
  };

  @Test
  void tenThousandRandomFlags() {
    Random random = new Random(42);
    for (int i = 0; i < 10_000; i++) {
      Flag flag = randomFlag(random);
      EnvironmentConfig config = random.nextInt(20) == 0 ? null : randomConfig(random);
      EvalContext ctx = randomContext(random);
      EvaluationResult r =
          Evaluator.evaluate(flag, config, ctx, random.nextBoolean() ? BoolValue.TRUE : null);
      assertThat(r).as("case %d", i).isNotNull();
      assertThat(r.reason()).isNotNull();
    }
  }

  private static String word(Random r) {
    return WORDS[r.nextInt(WORDS.length)];
  }

  private static Flag randomFlag(Random r) {
    if (r.nextInt(30) == 0) {
      return null;
    }
    List<Variation> variations = new ArrayList<>();
    int n = r.nextInt(4);
    for (int i = 0; i < n; i++) {
      variations.add(
          switch (r.nextInt(4)) {
            case 0 -> null;
            case 1 -> new Variation(word(r), BoolValue.of(r.nextBoolean()));
            case 2 -> new Variation(word(r), new StringValue("v"));
            default -> new Variation(r.nextBoolean() ? "off" : "on", BoolValue.of(r.nextBoolean()));
          });
    }
    if (r.nextBoolean()) {
      variations =
          List.of(new Variation("off", BoolValue.FALSE), new Variation("on", BoolValue.TRUE));
    }
    return new Flag(
        r.nextBoolean() ? "flag-x" : word(r),
        word(r),
        r.nextInt(5) == 0 ? word(r) : "boolean",
        variations,
        r.nextBoolean() ? "salt" : word(r),
        r.nextInt(10) == 0,
        r.nextInt(5) - 1);
  }

  private static EnvironmentConfig randomConfig(Random r) {
    Map<String, List<String>> targets = new HashMap<>();
    if (r.nextBoolean()) {
      List<String> users = new ArrayList<>();
      users.add(word(r));
      targets.put(r.nextBoolean() ? "on" : "off", users);
    }
    List<Rule> rules = new ArrayList<>();
    for (int i = r.nextInt(4); i > 0; i--) {
      List<Condition> conditions = new ArrayList<>();
      for (int j = r.nextInt(3); j > 0; j--) {
        List<String> values = new ArrayList<>();
        for (int k = r.nextInt(4); k > 0; k--) {
          values.add(word(r));
        }
        conditions.add(
            r.nextInt(15) == 0 ? null : new Condition(word(r), word(r), values, r.nextBoolean()));
      }
      rules.add(
          r.nextInt(15) == 0
              ? null
              : new Rule(r.nextBoolean() ? "r" + i : word(r), "", conditions, randomServe(r)));
    }
    return new EnvironmentConfig(
        r.nextBoolean(),
        r.nextBoolean() ? "off" : word(r),
        targets,
        rules,
        randomServe(r),
        r.nextInt(3));
  }

  private static Serve randomServe(Random r) {
    return switch (r.nextInt(4)) {
      case 0 -> null;
      case 1 -> new ServeVariation(r.nextBoolean() ? "on" : word(r));
      default -> {
        List<WeightedVariation> ws = new ArrayList<>();
        for (int i = r.nextInt(3); i > 0; i--) {
          ws.add(
              r.nextInt(10) == 0
                  ? null
                  : new WeightedVariation(
                      r.nextBoolean() ? "on" : "off",
                      r.nextBoolean() ? 50_000 : r.nextInt(200_000) - 50_000));
        }
        yield new ServeRollout(ws, r.nextBoolean() ? null : word(r));
      }
    };
  }

  private static EvalContext randomContext(Random r) {
    if (r.nextInt(10) == 0) {
      return null;
    }
    EvalContext.Builder b = EvalContext.builder(word(r));
    if (r.nextBoolean()) {
      b.attribute("platform", word(r));
    }
    if (r.nextBoolean()) {
      b.attribute("appVersion", word(r));
    }
    if (r.nextBoolean()) {
      b.attribute("location", r.nextDouble() * 180 - 90, r.nextDouble() * 360 - 180);
    }
    if (r.nextBoolean()) {
      b.attribute(r.nextBoolean() ? "age" : "location", r.nextDouble() * 100);
    }
    return b.build();
  }
}
