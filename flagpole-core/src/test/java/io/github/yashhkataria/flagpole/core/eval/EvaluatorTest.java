package io.github.yashhkataria.flagpole.core.eval;

import static io.github.yashhkataria.flagpole.core.Fixtures.cond;
import static io.github.yashhkataria.flagpole.core.Fixtures.config;
import static io.github.yashhkataria.flagpole.core.Fixtures.demoConfig;
import static io.github.yashhkataria.flagpole.core.Fixtures.demoFlag;
import static io.github.yashhkataria.flagpole.core.Fixtures.not;
import static io.github.yashhkataria.flagpole.core.Fixtures.rollout;
import static io.github.yashhkataria.flagpole.core.Fixtures.rule;
import static io.github.yashhkataria.flagpole.core.Fixtures.serve;
import static io.github.yashhkataria.flagpole.core.Fixtures.stringFlag;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.yashhkataria.flagpole.core.bucket.Bucketer;
import io.github.yashhkataria.flagpole.core.model.EnvironmentConfig;
import io.github.yashhkataria.flagpole.core.model.ErrorKind;
import io.github.yashhkataria.flagpole.core.model.EvalContext;
import io.github.yashhkataria.flagpole.core.model.EvaluationResult;
import io.github.yashhkataria.flagpole.core.model.Flag;
import io.github.yashhkataria.flagpole.core.model.FlagValue;
import io.github.yashhkataria.flagpole.core.model.FlagValue.BoolValue;
import io.github.yashhkataria.flagpole.core.model.FlagValue.StringValue;
import io.github.yashhkataria.flagpole.core.model.Reason;
import io.github.yashhkataria.flagpole.core.model.Serve.ServeRollout;
import io.github.yashhkataria.flagpole.core.model.WeightedVariation;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class EvaluatorTest {

  private static final BoolValue DEFAULT = BoolValue.FALSE;

  // A user id that falls in the 20% "on" part of the android-beta rule, and one that doesn't.
  private static final String IN_20_PERCENT = firstUser(b -> b < 20_000);
  private static final String OUT_OF_20_PERCENT = firstUser(b -> b >= 20_000);

  // ------------------------------------------------- the demo flag, every path

  static Stream<Arguments> demoFlagPaths() {
    EvalContext.Builder android5 =
        EvalContext.builder(IN_20_PERCENT).attribute("platform", "android");
    return Stream.of(
        path("targeted user", EvalContext.builder("yash").build(), "on", "TARGET_MATCH", null),
        path(
            "android 5.12 in the 20%",
            android5.attribute("appVersion", "5.12.0").build(), "on", "RULE_MATCH", "android-beta"),
        path(
            "android 5.12 outside the 20%",
            EvalContext.builder(OUT_OF_20_PERCENT)
                .attribute("platform", "android")
                .attribute("appVersion", "5.12.0")
                .build(),
            "off",
            "RULE_MATCH",
            "android-beta"),
        path(
            "android 4.9 skips the beta rule",
            EvalContext.builder(IN_20_PERCENT)
                .attribute("platform", "android")
                .attribute("appVersion", "4.9.0")
                .build(),
            "off",
            "FALLTHROUGH",
            null),
        path(
            "ios in Gurugram",
            EvalContext.builder("u1")
                .attribute("platform", "ios")
                .attribute("location", 28.46, 77.03)
                .build(),
            "on",
            "RULE_MATCH",
            "gurugram-pilot"),
        path(
            "web in Mumbai",
            EvalContext.builder("u1")
                .attribute("platform", "web")
                .attribute("location", 19.07, 72.87)
                .build(),
            "off",
            "FALLTHROUGH",
            null),
        path("no attributes", EvalContext.builder("u1").build(), "off", "FALLTHROUGH", null));
  }

  @ParameterizedTest(name = "{0} -> {2} ({3})")
  @MethodSource("demoFlagPaths")
  void everyDemoFlagPath(
      String name, EvalContext ctx, String variation, String reason, String ruleId) {
    EvaluationResult r = Evaluator.evaluate(demoFlag(), demoConfig(), ctx, DEFAULT);
    assertThat(r.variationKey()).isEqualTo(variation);
    assertThat(r.value()).isEqualTo(BoolValue.of(variation.equals("on")));
    assertThat(r.reason().kind()).isEqualTo(reason);
    if (ruleId != null) {
      assertThat(r.reason()).isInstanceOf(Reason.RuleMatch.class);
      assertThat(((Reason.RuleMatch) r.reason()).ruleId()).isEqualTo(ruleId);
    }
    assertThat(r.flagVersion()).isEqualTo(3);
    assertThat(r.configVersion()).isEqualTo(7);
  }

  @Test
  void killSwitchBeatsTargetsAndRules() {
    EnvironmentConfig off = withEnabled(demoConfig(), false);
    EvaluationResult r =
        Evaluator.evaluate(demoFlag(), off, EvalContext.builder("yash").build(), DEFAULT);
    assertThat(r.variationKey()).isEqualTo("off");
    assertThat(r.reason()).isEqualTo(Reason.OFF);
  }

  @Test
  void ruleIndexCountsFromZero() {
    EvaluationResult r =
        Evaluator.evaluate(
            demoFlag(),
            demoConfig(),
            EvalContext.builder("u1").attribute("location", 28.4595, 77.0266).build(),
            DEFAULT);
    assertThat(r.reason()).isEqualTo(new Reason.RuleMatch("gurugram-pilot", 1));
  }

  // --------------------------------------------- not found, errors, defaults

  @Test
  void missingFlagReturnsDefault() {
    EvaluationResult r =
        Evaluator.evaluate((PreparedFlag) null, EvalContext.builder("u").build(), BoolValue.TRUE);
    assertThat(r)
        .isEqualTo(new EvaluationResult(BoolValue.TRUE, null, Reason.FLAG_NOT_FOUND, 0, 0));
    assertThat(r.isDefault()).isTrue();
    assertThat(Evaluator.evaluate(null, demoConfig(), null, BoolValue.TRUE).reason())
        .isEqualTo(Reason.FLAG_NOT_FOUND);
  }

  @Test
  void archivedFlagIsNotFound() {
    Flag f = demoFlag();
    Flag archived =
        new Flag(f.key(), f.description(), f.type(), f.variations(), f.salt(), true, f.version());
    EvaluationResult r =
        Evaluator.evaluate(archived, demoConfig(), EvalContext.builder("yash").build(), DEFAULT);
    assertThat(r.reason()).isEqualTo(Reason.FLAG_NOT_FOUND);
    assertThat(r.value()).isEqualTo(DEFAULT);
  }

  @Test
  void malformedFlagReturnsDefaultWithErrorKind() {
    PreparedFlag p = PreparedFlag.prepare(demoFlag(), config(serve("maybe")));
    assertThat(p.isMalformed()).isTrue();
    assertThat(p.errors())
        .extracting(Object::toString)
        .containsExactly("fallthrough.variation: unknown variation \"maybe\"");
    EvaluationResult r = Evaluator.evaluate(p, EvalContext.builder("u").build(), BoolValue.TRUE);
    assertThat(r.value()).isEqualTo(BoolValue.TRUE);
    assertThat(r.reason()).isEqualTo(new Reason.Error(ErrorKind.MALFORMED_FLAG));
    assertThat(r.flagVersion()).isEqualTo(3);
  }

  @Test
  void missingBucketKeyReturnsDefault() {
    // android 5.x reaches the 20% rollout, but there is no userId to bucket by.
    EvaluationResult r =
        Evaluator.evaluate(
            demoFlag(),
            demoConfig(),
            EvalContext.builder(null)
                .attribute("platform", "android")
                .attribute("appVersion", "5.0.0")
                .build(),
            BoolValue.TRUE);
    assertThat(r.value()).isEqualTo(BoolValue.TRUE);
    assertThat(r.reason()).isEqualTo(new Reason.Error(ErrorKind.MISSING_BUCKET_KEY));
  }

  @Test
  void bucketByCustomAttributeAndNonStringIsMissing() {
    var byOrg = new ServeRollout(List.of(new WeightedVariation("on", 100_000)), "orgId");
    EnvironmentConfig cfg = config(byOrg);
    assertThat(
            Evaluator.evaluate(
                    demoFlag(),
                    cfg,
                    EvalContext.builder("u").attribute("orgId", "acme").build(),
                    DEFAULT)
                .variationKey())
        .isEqualTo("on");
    assertThat(
            Evaluator.evaluate(
                    demoFlag(),
                    cfg,
                    EvalContext.builder("u").attribute("orgId", 42).build(),
                    DEFAULT)
                .reason())
        .isEqualTo(new Reason.Error(ErrorKind.MISSING_BUCKET_KEY));
  }

  @Test
  void rolloutBucketsByFlagKeySaltAndValue() {
    for (String user : List.of("u1", "u2", "u3", "यश", "🙂")) {
      int bucket = Bucketer.bucket("calc-multiply", "s4lt", user);
      String expected = bucket < 30_000 ? "on" : "off";
      EvaluationResult r =
          Evaluator.evaluate(
              demoFlag(),
              config(rollout("on", 30_000, "off", 70_000)),
              EvalContext.builder(user).build(),
              DEFAULT);
      assertThat(r.variationKey()).as(user).isEqualTo(expected);
      assertThat(r.reason()).isEqualTo(Reason.FALLTHROUGH);
    }
  }

  static Stream<Arguments> wrongTypes() {
    return Stream.of(
        Arguments.of(demoFlag(), config(serve("on")), new StringValue("x")),
        Arguments.of(
            stringFlag(),
            new EnvironmentConfig(true, "red", Map.of(), List.of(), serve("blue"), 1),
            BoolValue.TRUE),
        Arguments.of(
            stringFlag(),
            new EnvironmentConfig(false, "red", Map.of(), List.of(), serve("blue"), 1),
            BoolValue.TRUE));
  }

  @ParameterizedTest
  @MethodSource("wrongTypes")
  void wrongTypeReturnsDefault(Flag flag, EnvironmentConfig cfg, FlagValue def) {
    EvaluationResult r = Evaluator.evaluate(flag, cfg, EvalContext.builder("u").build(), def);
    assertThat(r.value()).isEqualTo(def);
    assertThat(r.variationKey()).isNull();
    assertThat(r.reason()).isEqualTo(new Reason.Error(ErrorKind.WRONG_TYPE));
  }

  @Test
  void stringFlagServesItsValue() {
    EvaluationResult r =
        Evaluator.evaluate(
            stringFlag(),
            new EnvironmentConfig(true, "red", Map.of(), List.of(), serve("green"), 1),
            null,
            new StringValue("#000000"));
    assertThat(r.value()).isEqualTo(new StringValue("#00ff00"));
    assertThat(r.reason()).isEqualTo(Reason.FALLTHROUGH);
  }

  @Test
  void nullDefaultAcceptsAnyType() {
    EvaluationResult r = Evaluator.evaluate(demoFlag(), config(serve("on")), null, null);
    assertThat(r.value()).isEqualTo(BoolValue.TRUE);
  }

  // ------------------------------------------------------- rules and conditions

  @Test
  void firstMatchingRuleWins() {
    EnvironmentConfig cfg =
        config(
            serve("off"),
            rule("first", serve("on"), cond("platform", "in", "android")),
            rule("second", serve("off"), cond("platform", "in", "android")));
    EvaluationResult r =
        Evaluator.evaluate(
            demoFlag(),
            cfg,
            EvalContext.builder("u").attribute("platform", "android").build(),
            DEFAULT);
    assertThat(r.reason()).isEqualTo(new Reason.RuleMatch("first", 0));
  }

  @Test
  void ruleWithNoConditionsMatchesEveryone() {
    EnvironmentConfig cfg = config(serve("off"), rule("all", serve("on")));
    assertThat(Evaluator.evaluate(demoFlag(), cfg, null, DEFAULT).variationKey()).isEqualTo("on");
  }

  @Test
  void conditionsAreAnded() {
    EnvironmentConfig cfg =
        config(
            serve("off"),
            rule("both", serve("on"), cond("platform", "in", "ios"), cond("country", "in", "IN")));
    assertThat(
            match(
                cfg,
                EvalContext.builder("u")
                    .attribute("platform", "ios")
                    .attribute("country", "IN")
                    .build()))
        .isTrue();
    assertThat(
            match(
                cfg,
                EvalContext.builder("u")
                    .attribute("platform", "ios")
                    .attribute("country", "US")
                    .build()))
        .isFalse();
    assertThat(match(cfg, EvalContext.builder("u").attribute("platform", "ios").build())).isFalse();
  }

  /**
   * One row per operator case: attribute, operator, values, negate, the context's value, match? The
   * context value is a String, Double, Boolean, double[] location, or null for missing.
   */
  static Stream<Arguments> operators() {
    Object missing = null;
    return Stream.of(
        // in: strings
        op("platform", "in", "android,ios", false, "ios", true),
        op("platform", "in", "android,ios", false, "web", false),
        op("platform", "in", "android", false, "Android", false), // case-sensitive
        op("platform", "in", "android", true, "web", true), // negate
        op("platform", "in", "android", true, "android", false),
        op("platform", "in", "android", true, missing, false), // negate never matches missing
        op("platform", "in", "android", false, missing, false),
        // in: numbers and booleans
        op("age", "in", "18,21", false, 21.0, true),
        op("age", "in", "1.0", false, 1.0, true), // numeric: 1 matches "1.0"
        op("age", "in", "0", false, -0.0, true),
        op("age", "in", "18", false, 19.0, false),
        op("beta", "in", "true", false, true, true),
        op("beta", "in", "true", false, false, false),
        op("beta", "in", "true", true, false, true),
        op("beta", "in", "1", false, true, false), // "1" is not "true"
        op("place", "in", "x", false, new double[] {1, 2}, false), // location: wrong type
        op("place", "in", "x", true, new double[] {1, 2}, false), // ...even negated
        // no name is special: values are compared exactly as they are
        op("country", "in", "IN,US", false, "IN", true),
        op("country", "in", "IN", false, "in", false),
        op("city", "in", "Delhi,Bengaluru", false, "Delhi", true),
        op("anything at all!", "in", "x", false, "x", true),
        // string operators
        op("city", "startsWith", "Gur,Del", false, "Gurugram", true),
        op("city", "startsWith", "gur", false, "Gurugram", false),
        op("city", "endsWith", "gram", false, "Gurugram", true),
        op("city", "contains", "ugr", false, "Gurugram", true),
        op("city", "contains", "xyz", true, "Gurugram", true),
        op("city", "contains", "", false, "Gurugram", true), // "" is in every string
        op("score", "startsWith", "1", false, 12.0, false), // number: wrong type
        op("score", "startsWith", "1", true, 12.0, false), // ...even negated
        // numbers
        op("age", "lt", "18", false, 17.0, true),
        op("age", "lt", "18", false, 18.0, false),
        op("age", "lte", "18", false, 18.0, true),
        op("age", "gt", "18", false, 18.5, true),
        op("age", "gte", "1e3", false, 1000.0, true),
        op("age", "gte", "-5", false, -5.0, true),
        op("age", "lt", "18", false, "17", false), // string: wrong type
        op("age", "lt", "18", true, "17", false), // ...even negated
        // semver
        op("appVersion", "semverGte", "5.0.0", false, "5.12.0", true),
        op("appVersion", "semverGt", "1.9.0", false, "1.10.0", true),
        op("appVersion", "semverLt", "1.0.0", false, "1.0.0-rc.1", true),
        op("appVersion", "semverEq", "1.0.0", false, "1.0.0+build.7", true),
        op("appVersion", "semverLte", "2.0.0", false, "2.0.0", true),
        op("appVersion", "semverGte", "5.0.0", false, "4.99.99", false),
        op("appVersion", "semverGte", "5.0.0", true, "4.99.99", true),
        op("appVersion", "semverGte", "5.0.0", false, "v5.0.0", false), // not a semver
        op("appVersion", "semverGte", "5.0.0", true, "v5.0.0", false), // ...even negated
        op("appVersion", "semverGte", "5.0.0", false, missing, false),
        // location
        op(
            "location",
            "withinRadiusKm",
            "28.4595,77.0266,10",
            false,
            new double[] {28.46, 77.03},
            true),
        op(
            "location",
            "withinRadiusKm",
            "28.4595,77.0266,10",
            false,
            new double[] {28.61, 77.21},
            false), // New Delhi, ~25 km
        op(
            "location",
            "withinRadiusKm",
            "28.4595,77.0266,10",
            true,
            new double[] {28.61, 77.21},
            true),
        op("location", "withinRadiusKm", "0,179.9,50", false, new double[] {0, -179.9}, true),
        op("location", "withinRadiusKm", "28,77,10", false, "28,77", false)); // wrong type
  }

  @ParameterizedTest(name = "{0} {1} {2} negate={3} value={4} -> {5}")
  @MethodSource("operators")
  void operatorsThroughTheEvaluator(
      String attribute,
      String operator,
      String values,
      boolean negate,
      Object value,
      boolean expected) {
    String[] vs = values.split(",", -1);
    EnvironmentConfig cfg =
        config(
            serve("off"),
            rule(
                "r1",
                serve("on"),
                negate ? not(attribute, operator, vs) : cond(attribute, operator, vs)));
    assertThat(match(cfg, contextWith(attribute, value))).isEqualTo(expected);
  }

  @Test
  void radiusIncludesTheBoundary() {
    double d = io.github.yashhkataria.flagpole.core.operator.Geo.distanceKm(0, 0, 0, 1);
    EvalContext atBoundary = EvalContext.builder("u").attribute("location", 0, 1).build();
    EnvironmentConfig exactly =
        config(
            serve("off"),
            rule(
                "r1",
                serve("on"),
                cond("location", "withinRadiusKm", "0", "0", Double.toString(d))));
    EnvironmentConfig justShort =
        config(
            serve("off"),
            rule(
                "r1",
                serve("on"),
                cond("location", "withinRadiusKm", "0", "0", Double.toString(d - 1e-9))));
    assertThat(match(exactly, atBoundary)).isTrue();
    assertThat(match(justShort, atBoundary)).isFalse();
  }

  @Test
  void targetsAreCheckedBeforeRules() {
    EnvironmentConfig cfg =
        new EnvironmentConfig(
            true,
            "off",
            Map.of("off", List.of("u1")),
            List.of(rule("all", serve("on"))),
            serve("on"),
            1);
    EvaluationResult r =
        Evaluator.evaluate(demoFlag(), cfg, EvalContext.builder("u1").build(), DEFAULT);
    assertThat(r.variationKey()).isEqualTo("off");
    assertThat(r.reason()).isEqualTo(Reason.TARGET_MATCH);
  }

  @Test
  void userIdIsAnAttributeForRules() {
    EnvironmentConfig cfg =
        config(serve("off"), rule("staff", serve("on"), cond("userId", "endsWith", "@acme.com")));
    assertThat(match(cfg, EvalContext.builder("ana@acme.com").build())).isTrue();
    assertThat(match(cfg, EvalContext.builder("bo@other.com").build())).isFalse();
  }

  @Test
  void preparedResultsAreReusedNotRebuilt() {
    PreparedFlag p = PreparedFlag.prepare(demoFlag(), demoConfig());
    EvalContext ctx = EvalContext.builder("u").attribute("location", 28.46, 77.03).build();
    assertThat(Evaluator.evaluate(p, ctx, DEFAULT)).isSameAs(Evaluator.evaluate(p, ctx, DEFAULT));
  }

  // ----------------------------------------------------------- helpers

  private static boolean match(EnvironmentConfig cfg, EvalContext ctx) {
    PreparedFlag prepared = PreparedFlag.prepare(demoFlag(), cfg);
    assertThat(prepared.errors()).as("test flag must be valid").isEmpty();
    EvaluationResult r = Evaluator.evaluate(prepared, ctx, DEFAULT);
    assertThat(r.reason()).isNotInstanceOf(Reason.Error.class);
    return "on".equals(r.variationKey());
  }

  private static EvalContext contextWith(String attribute, Object value) {
    EvalContext.Builder b = EvalContext.builder("u");
    switch (value) {
      case null -> {}
      case String s -> b.attribute(attribute, s);
      case Double d -> b.attribute(attribute, d);
      case Boolean bool -> b.attribute(attribute, bool);
      case double[] loc -> b.attribute(attribute, loc[0], loc[1]);
      default -> throw new IllegalArgumentException(value.toString());
    }
    return b.build();
  }

  private static Arguments op(
      String attribute,
      String operator,
      String values,
      boolean negate,
      Object value,
      boolean expected) {
    return Arguments.of(attribute, operator, values, negate, value, expected);
  }

  private static Arguments path(
      String name, EvalContext ctx, String variation, String reason, String ruleId) {
    return Arguments.of(name, ctx, variation, reason, ruleId);
  }

  private static EnvironmentConfig withEnabled(EnvironmentConfig c, boolean enabled) {
    return new EnvironmentConfig(
        enabled, c.offVariation(), c.targets(), c.rules(), c.fallthrough(), c.version());
  }

  private static String firstUser(java.util.function.IntPredicate bucketTest) {
    for (int i = 0; ; i++) {
      String id = "user-" + i;
      if (bucketTest.test(Bucketer.bucket("calc-multiply", "s4lt", id))) {
        return id;
      }
    }
  }

  @Test
  void aContextLeavesOutValuesThatMakeNoSense() {
    EvalContext ctx =
        EvalContext.builder("u")
            .attribute("location", 200, 77.03)
            .attribute("age", Double.NaN)
            .attribute(null, "x")
            .attribute("platform", (String) null)
            .attribute("visits", (Integer) null)
            .attribute("paying", (Boolean) null)
            .attribute("home", null, 77.03)
            .build();
    assertThat(ctx.attributes()).containsOnlyKeys("userId");
  }
}
