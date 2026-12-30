package io.github.yashhkataria.flagpole.core.bench;

import io.github.yashhkataria.flagpole.core.eval.Evaluator;
import io.github.yashhkataria.flagpole.core.eval.PreparedFlag;
import io.github.yashhkataria.flagpole.core.model.Condition;
import io.github.yashhkataria.flagpole.core.model.EnvironmentConfig;
import io.github.yashhkataria.flagpole.core.model.EvalContext;
import io.github.yashhkataria.flagpole.core.model.EvaluationResult;
import io.github.yashhkataria.flagpole.core.model.Flag;
import io.github.yashhkataria.flagpole.core.model.FlagValue.BoolValue;
import io.github.yashhkataria.flagpole.core.model.Rule;
import io.github.yashhkataria.flagpole.core.model.Serve.ServeRollout;
import io.github.yashhkataria.flagpole.core.model.Serve.ServeVariation;
import io.github.yashhkataria.flagpole.core.model.Variation;
import io.github.yashhkataria.flagpole.core.model.WeightedVariation;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;

/**
 * Phase 1 measurements: ns per evaluation of the demo flag (target under 1 µs) on each path, and of
 * a flag with 100 rules where only the last one matches. Run with {@code make bench}; the gc
 * profiler reports bytes allocated per evaluation ({@code gc.alloc.rate.norm}).
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class EvaluatorBenchmark {

  private PreparedFlag demo;
  private PreparedFlag hundredRules;
  private Flag demoFlag;
  private EnvironmentConfig demoConfig;
  private EnvironmentConfig hundredRulesConfig;

  private EvalContext targeted;
  private EvalContext androidBeta;
  private EvalContext gurugram;
  private EvalContext fallthrough;
  private EvalContext matchesLastRule;

  @Setup
  public void setUp() {
    demoFlag =
        new Flag(
            "calc-multiply",
            "",
            Flag.TYPE_BOOLEAN,
            List.of(new Variation("off", BoolValue.FALSE), new Variation("on", BoolValue.TRUE)),
            "s4lt",
            false,
            1);
    demoConfig =
        new EnvironmentConfig(
            true,
            "off",
            Map.of("on", List.of("yash")),
            List.of(
                new Rule(
                    "android-beta",
                    "",
                    List.of(
                        cond("platform", "in", "android"),
                        cond("appVersion", "semverGte", "5.0.0")),
                    new ServeRollout(
                        List.of(
                            new WeightedVariation("on", 20_000),
                            new WeightedVariation("off", 80_000)),
                        null)),
                new Rule(
                    "gurugram-pilot",
                    "",
                    List.of(cond("location", "withinRadiusKm", "28.4595", "77.0266", "10")),
                    new ServeVariation("on"))),
            new ServeVariation("off"),
            1);
    demo = PreparedFlag.prepare(demoFlag, demoConfig);

    List<Rule> rules = new ArrayList<>();
    for (int i = 0; i < 99; i++) {
      rules.add(
          new Rule(
              "rule-" + i,
              "",
              List.of(cond("platform", "in", "p" + i, "q" + i), cond("country", "in", "ZZ")),
              new ServeVariation("on")));
    }
    rules.add(
        new Rule(
            "last",
            "",
            List.of(cond("platform", "in", "android"), cond("appVersion", "semverGte", "5.0.0")),
            new ServeVariation("on")));
    hundredRulesConfig =
        new EnvironmentConfig(true, "off", Map.of(), rules, new ServeVariation("off"), 1);
    hundredRules = PreparedFlag.prepare(demoFlag, hundredRulesConfig);
    if (demo.isMalformed() || hundredRules.isMalformed()) {
      throw new IllegalStateException(demo.errors() + " " + hundredRules.errors());
    }

    targeted = EvalContext.builder("yash").build();
    androidBeta =
        EvalContext.builder("user-42")
            .attribute("platform", "android")
            .attribute("appVersion", "5.12.0")
            .build();
    gurugram =
        EvalContext.builder("user-42")
            .attribute("platform", "ios")
            .attribute("appVersion", "5.12.0")
            .attribute("location", 28.46, 77.03)
            .build();
    fallthrough =
        EvalContext.builder("user-42")
            .attribute("platform", "web")
            .attribute("appVersion", "5.12.0")
            .attribute("location", 19.07, 72.87)
            .build();
    matchesLastRule =
        EvalContext.builder("user-42")
            .attribute("platform", "android")
            .attribute("country", "IN")
            .attribute("appVersion", "5.12.0")
            .build();
  }

  private static Condition cond(String attribute, String operator, String... values) {
    return new Condition(attribute, operator, List.of(values), false);
  }

  /** Step 4: a hash-map lookup. */
  @Benchmark
  public EvaluationResult demoTargetMatch() {
    return Evaluator.evaluate(demo, targeted, BoolValue.FALSE);
  }

  /** Rule 1: in + semver, then a 20% rollout (string concat + MurmurHash3). */
  @Benchmark
  public EvaluationResult demoRolloutRule() {
    return Evaluator.evaluate(demo, androidBeta, BoolValue.FALSE);
  }

  /** Rule 1 fails, rule 2 matches: haversine, then a fixed variation. */
  @Benchmark
  public EvaluationResult demoRadiusRule() {
    return Evaluator.evaluate(demo, gurugram, BoolValue.FALSE);
  }

  /** Both rules checked and fail, then the fallthrough. */
  @Benchmark
  public EvaluationResult demoFallthrough() {
    return Evaluator.evaluate(demo, fallthrough, BoolValue.FALSE);
  }

  /** 99 rules fail on their first condition; the 100th matches. */
  @Benchmark
  public EvaluationResult hundredRulesLastMatches() {
    return Evaluator.evaluate(hundredRules, matchesLastRule, BoolValue.FALSE);
  }

  /** What every flag change costs: validate and prepare the demo flag. */
  @Benchmark
  public PreparedFlag prepareDemoFlag() {
    return PreparedFlag.prepare(demoFlag, demoConfig);
  }

  /** The one-call shortcut (prepare + evaluate): why applications keep a PreparedFlag. */
  @Benchmark
  public EvaluationResult unpreparedDemoRadiusRule() {
    return Evaluator.evaluate(demoFlag, demoConfig, gurugram, BoolValue.FALSE);
  }
}
