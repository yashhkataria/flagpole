package io.github.yashhkataria.flagpole.core.validate;

import static io.github.yashhkataria.flagpole.core.Fixtures.cond;
import static io.github.yashhkataria.flagpole.core.Fixtures.config;
import static io.github.yashhkataria.flagpole.core.Fixtures.demoConfig;
import static io.github.yashhkataria.flagpole.core.Fixtures.demoFlag;
import static io.github.yashhkataria.flagpole.core.Fixtures.rollout;
import static io.github.yashhkataria.flagpole.core.Fixtures.rule;
import static io.github.yashhkataria.flagpole.core.Fixtures.serve;
import static io.github.yashhkataria.flagpole.core.Fixtures.stringFlag;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.yashhkataria.flagpole.core.model.Condition;
import io.github.yashhkataria.flagpole.core.model.EnvironmentConfig;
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
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class ValidatorTest {

  @Test
  void demoFlagIsValid() {
    assertThat(Validator.validate(demoFlag())).isEmpty();
    assertThat(Validator.validate(demoFlag(), demoConfig())).isEmpty();
    assertThat(
            Validator.validate(
                stringFlag(),
                new EnvironmentConfig(true, "red", Map.of(), List.of(), serve("blue"), 1)))
        .isEmpty();
  }

  // ---------------------------------------------------------------- flag

  static Stream<Arguments> badFlags() {
    Flag ok = demoFlag();
    List<Variation> offOn = ok.variations();
    return Stream.of(
        bad("key with capitals", flag("Calc", "boolean", offOn, "s"), "key", "must match"),
        bad("one-character key", flag("a", "boolean", offOn, "s"), "key", "must match"),
        bad("null key", flag(null, "boolean", offOn, "s"), "key", "got null"),
        bad("unknown type", flag("f1", "number", offOn, "s"), "type", "unknown type \"number\""),
        bad("empty salt", flag("f1", "boolean", offOn, " "), "salt", "must not be empty"),
        bad(
            "one variation",
            flag("f1", "string", List.of(new Variation("a", new StringValue("x"))), "s"),
            "variations",
            "at least 2"),
        bad(
            "boolean flag with on/off swapped",
            flag("f1", "boolean", List.of(offOn.get(1), offOn.get(0)), "s"),
            "variations",
            "exactly [{off: false}, {on: true}]"),
        bad(
            "string value in a boolean flag",
            flag(
                "f1",
                "boolean",
                List.of(offOn.get(0), new Variation("on", new StringValue("yes"))),
                "s"),
            "variations[1].value",
            "a boolean flag can't have a string value"),
        bad(
            "boolean value in a string flag",
            flag(
                "f1",
                "string",
                List.of(
                    new Variation("a", new StringValue("x")), new Variation("b", BoolValue.TRUE)),
                "s"),
            "variations[1].value",
            "can't have a boolean value"),
        bad(
            "duplicate variation key",
            flag(
                "f1",
                "string",
                List.of(
                    new Variation("a", new StringValue("x")),
                    new Variation("a", new StringValue("y"))),
                "s"),
            "variations[1].key",
            "duplicate variation key \"a\""),
        bad(
            "variation key with a space",
            flag(
                "f1",
                "string",
                List.of(
                    new Variation("a b", new StringValue("x")),
                    new Variation("c", new StringValue("y"))),
                "s"),
            "variations[0].key",
            "must match"),
        bad(
            "null variation",
            flag(
                "f1", "string", Arrays.asList(new Variation("a", new StringValue("x")), null), "s"),
            "variations[1]",
            "must not be null"),
        bad(
            "null value",
            flag(
                "f1",
                "string",
                List.of(new Variation("a", new StringValue("x")), new Variation("b", null)),
                "s"),
            "variations[1].value",
            "must not be null"),
        bad(
            "negative version",
            new Flag("f1", "", "boolean", offOn, "s", false, -1),
            "version",
            "must not be negative"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("badFlags")
  void rejectsBadFlags(String name, Flag flag, String path, String message) {
    assertThat(Validator.validate(flag))
        .anySatisfy(
            e -> {
              assertThat(e.path()).isEqualTo(path);
              assertThat(e.message()).contains(message);
            });
  }

  // -------------------------------------------------------------- config

  static Stream<Arguments> badConfigs() {
    return Stream.of(
        badCfg(
            "unknown operator gives the documented example",
            config(
                serve("off"),
                rule("r0", serve("on"), cond("platform", "in", "x")),
                rule("r1", serve("on"), cond("userId", "regex", ".*"))),
            "rules[1].conditions[0].operator",
            "unknown operator \"regex\""),
        badCfg(
            "unknown off variation",
            new EnvironmentConfig(true, "maybe", Map.of(), List.of(), serve("off"), 1),
            "offVariation",
            "unknown variation \"maybe\""),
        badCfg(
            "missing off variation",
            new EnvironmentConfig(true, null, Map.of(), List.of(), serve("off"), 1),
            "offVariation",
            "must name a variation"),
        badCfg(
            "missing fallthrough",
            new EnvironmentConfig(true, "off", Map.of(), List.of(), null, 1),
            "fallthrough",
            "must not be null"),
        badCfg(
            "fallthrough to unknown variation",
            config(serve("maybe")),
            "fallthrough.variation",
            "unknown variation \"maybe\""),
        badCfg(
            "target list for unknown variation",
            new EnvironmentConfig(
                true, "off", Map.of("maybe", List.of("u1")), List.of(), serve("off"), 1),
            "targets.maybe",
            "unknown variation"),
        badCfg(
            "user targeted at two variations",
            new EnvironmentConfig(
                true,
                "off",
                ordered("on", List.of("u1", "u2"), "off", List.of("u2")),
                List.of(),
                serve("off"),
                1),
            "targets.off[0]",
            "user \"u2\" is already targeted at variation \"on\""),
        badCfg(
            "empty user id",
            new EnvironmentConfig(
                true, "off", Map.of("on", List.of("")), List.of(), serve("off"), 1),
            "targets.on[0]",
            "must not be empty"),
        badCfg(
            "rule id missing",
            config(serve("off"), new Rule(null, "", List.of(), serve("on"))),
            "rules[0].id",
            "must match"),
        badCfg(
            "duplicate rule id",
            config(serve("off"), rule("same", serve("on")), rule("same", serve("off"))),
            "rules[1].id",
            "duplicate rule id \"same\""),
        badCfg(
            "rule without serve",
            config(serve("off"), new Rule("r0", "", List.of(), null)),
            "rules[0].serve",
            "must not be null"),
        badCfg(
            "null rule",
            new EnvironmentConfig(
                true, "off", Map.of(), Collections.singletonList(null), serve("off"), 1),
            "rules[0]",
            "must not be null"),
        badCfg(
            "weights don't sum to 100%",
            config(rollout("on", 20_000, "off", 70_000)),
            "fallthrough.rollout",
            "sum to 100000 (100%), got 90000"),
        badCfg(
            "negative weight",
            config(rollout("on", -1, "off", 100_001)),
            "fallthrough.rollout[0].weight",
            "must be from 0 to 100000"),
        badCfg(
            "rollout to unknown variation",
            config(rollout("on", 50_000, "maybe", 50_000)),
            "fallthrough.rollout[1].variation",
            "unknown variation \"maybe\""),
        badCfg(
            "same variation twice in a rollout",
            config(rollout("on", 50_000, "on", 50_000)),
            "fallthrough.rollout[1].variation",
            "appears twice"),
        badCfg(
            "empty rollout",
            config(new ServeRollout(List.of(), null)),
            "fallthrough.rollout",
            "must not be empty"),
        badCfg(
            "blank bucketBy",
            config(new ServeRollout(List.of(new WeightedVariation("on", 100_000)), " ")),
            "fallthrough.bucketBy",
            "must not be empty"),
        badCond("empty attribute", cond(" ", "in", "x"), "attribute", "must not be empty"),
        badCond("in with no values", cond("platform", "in"), "values", "at least 1 value"),
        badCond(
            "null value",
            new Condition("platform", "in", Arrays.asList("a", null), false),
            "values[1]",
            "must not be null"),
        badCond("lt with two values", cond("age", "lt", "1", "2"), "values", "exactly 1 value"),
        badCond("lt on a word", cond("age", "lt", "ten"), "values[0]", "not a number: \"ten\""),
        badCond("gt on NaN", cond("age", "gt", "NaN"), "values[0]", "not a number"),
        badCond("gte on hex", cond("age", "gte", "0x10"), "values[0]", "not a number"),
        badCond(
            "semver with a v",
            cond("appVersion", "semverGte", "v5.0.0"),
            "values[0]",
            "not a SemVer 2.0 version"),
        badCond(
            "semver with no value", cond("appVersion", "semverEq"), "values", "exactly 1 value"),
        badCond(
            "radius with two values",
            cond("location", "withinRadiusKm", "28", "77"),
            "values",
            "exactly 3 values"),
        badCond(
            "latitude out of range",
            cond("location", "withinRadiusKm", "91", "77", "10"),
            "values[0]",
            "latitude must be a number from -90 to 90"),
        badCond(
            "longitude out of range",
            cond("location", "withinRadiusKm", "28", "181", "10"),
            "values[1]",
            "longitude must be a number from -180 to 180"),
        badCond(
            "zero radius",
            cond("location", "withinRadiusKm", "28", "77", "0"),
            "values[2]",
            "above 0"),
        badCond(
            "a number comparison on the user id",
            cond("userId", "lt", "5"),
            "operator",
            "can't apply to userId, which is text"),
        badCond(
            "a radius on the user id",
            cond("userId", "withinRadiusKm", "28", "77", "10"),
            "operator",
            "can't apply to userId, which is text"));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"city", "location", "appVersion", "plan", "Store ID", "\u0936\u0939\u0930"})
  void anyAttributeNameWorksWithAnyComparison(String name) {
    for (Condition c :
        List.of(
            cond(name, "in", "x"),
            cond(name, "startsWith", "x"),
            cond(name, "gte", "5"),
            cond(name, "semverGte", "5.0.0"),
            cond(name, "withinRadiusKm", "28", "77", "10"))) {
      EnvironmentConfig config =
          new EnvironmentConfig(
              true,
              "off",
              Map.of(),
              List.of(
                  new Rule(
                      "r1",
                      null,
                      List.of(c),
                      new ServeRollout(List.of(new WeightedVariation("on", 100_000)), name))),
              new ServeVariation("off"),
              1);
      assertThat(Validator.validate(demoFlag(), config)).isEmpty();
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("badConfigs")
  void rejectsBadConfigs(String name, EnvironmentConfig config, String path, String message) {
    assertThat(Validator.validate(demoFlag(), config))
        .anySatisfy(
            e -> {
              assertThat(e.path()).isEqualTo(path);
              assertThat(e.message()).contains(message);
            });
  }

  @Test
  void documentedExampleReadsAsOneLine() {
    var config =
        config(
            serve("off"),
            rule("r0", serve("on"), cond("platform", "in", "x")),
            rule("r1", serve("on"), cond("userId", "regex", ".*")));
    assertThat(Validator.validate(demoFlag(), config))
        .extracting(ValidationError::toString)
        .containsExactly("rules[1].conditions[0].operator: unknown operator \"regex\"");
  }

  // -------------------------------------------------------------- limits

  @Test
  void limitsAreInclusive() {
    List<String> thousandUsers = IntStream.range(0, 1000).mapToObj(i -> "u" + i).toList();
    List<String> tenThousandValues = IntStream.range(0, 10_000).mapToObj(i -> "v" + i).toList();
    List<Condition> twentyConditions =
        IntStream.range(0, 20).mapToObj(i -> cond("platform", "in", "p" + i)).toList();
    List<Rule> hundredRules = new ArrayList<>();
    for (int i = 0; i < 99; i++) {
      hundredRules.add(rule("r" + i, serve("on"), cond("platform", "in", "x")));
    }
    hundredRules.add(new Rule("last", "", twentyConditions, serve("on")));
    hundredRules.set(
        0, rule("r0", serve("on"), new Condition("platform", "in", tenThousandValues, false)));
    var atLimits =
        new EnvironmentConfig(
            true, "off", Map.of("on", thousandUsers), hundredRules, serve("off"), 1);
    assertThat(Validator.validate(demoFlag(), atLimits)).isEmpty();
  }

  static Stream<Arguments> overLimits() {
    List<Rule> rules = new ArrayList<>();
    for (int i = 0; i < 101; i++) {
      rules.add(rule("r" + i, serve("on")));
    }
    return Stream.of(
        Arguments.of(
            "101 rules",
            new EnvironmentConfig(true, "off", Map.of(), rules, serve("off"), 1),
            "rules",
            "at most 100 rules, got 101"),
        Arguments.of(
            "21 conditions",
            config(
                serve("off"),
                new Rule(
                    "r0",
                    "",
                    IntStream.range(0, 21).mapToObj(i -> cond("platform", "in", "x")).toList(),
                    serve("on"))),
            "rules[0].conditions",
            "at most 20 conditions per rule, got 21"),
        Arguments.of(
            "10,001 values",
            config(
                serve("off"),
                rule(
                    "r0",
                    serve("on"),
                    new Condition(
                        "platform",
                        "in",
                        IntStream.range(0, 10_001).mapToObj(i -> "v" + i).toList(),
                        false))),
            "rules[0].conditions[0].values",
            "at most 10000 values per condition, got 10001"),
        Arguments.of(
            "1,001 target users",
            new EnvironmentConfig(
                true,
                "off",
                Map.of("on", IntStream.range(0, 1001).mapToObj(i -> "u" + i).toList()),
                List.of(),
                serve("off"),
                1),
            "targets.on",
            "at most 1000 users per variation, got 1001"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("overLimits")
  void rejectsOverLimits(String name, EnvironmentConfig config, String path, String message) {
    assertThat(Validator.validate(demoFlag(), config))
        .anySatisfy(
            e -> {
              assertThat(e.path()).isEqualTo(path);
              assertThat(e.message()).isEqualTo(message);
            });
  }

  @Test
  void stopsReportingAfterMaxErrors() {
    List<Rule> rules = new ArrayList<>();
    for (int i = 0; i < 100; i++) {
      rules.add(rule("r" + i, serve("nope-a"), cond("platform", "regex", "x")));
    }
    var errors =
        Validator.validate(
            demoFlag(), new EnvironmentConfig(true, "off", Map.of(), rules, serve("off"), 1));
    assertThat(errors).hasSize(Validator.MAX_ERRORS + 1);
    assertThat(errors.getLast().message()).startsWith("too many errors");
  }

  @Test
  void documentPathsIncludeTheEnvironment() {
    var errors =
        Validator.validate(demoFlag(), Map.of("prod", config(serve("maybe")), "dev", demoConfig()));
    assertThat(errors)
        .extracting(ValidationError::toString)
        .containsExactly("environments.prod.fallthrough.variation: unknown variation \"maybe\"");
  }

  @Test
  void nullInputsAreReportedNotThrown() {
    assertThat(Validator.validate((Flag) null))
        .extracting(ValidationError::message)
        .containsExactly("flag is missing");
    assertThat(Validator.validate(demoFlag(), (EnvironmentConfig) null))
        .extracting(ValidationError::message)
        .containsExactly("configuration is missing");
  }

  // ------------------------------------------------------------- helpers

  private static Flag flag(String key, String type, List<Variation> variations, String salt) {
    return new Flag(key, "", type, variations, salt, false, 1);
  }

  private static Arguments bad(String name, Flag flag, String path, String message) {
    return Arguments.of(name, flag, path, message);
  }

  private static Arguments badCfg(String name, EnvironmentConfig c, String path, String message) {
    return Arguments.of(name, c, path, message);
  }

  private static Arguments badCond(String name, Condition c, String path, String message) {
    Serve on = serve("on");
    return Arguments.of(
        name, config(serve("off"), rule("r0", on, c)), "rules[0].conditions[0]." + path, message);
  }

  private static Map<String, List<String>> ordered(
      String k1, List<String> v1, String k2, List<String> v2) {
    Map<String, List<String>> m = new LinkedHashMap<>();
    m.put(k1, v1);
    m.put(k2, v2);
    return m;
  }
}
