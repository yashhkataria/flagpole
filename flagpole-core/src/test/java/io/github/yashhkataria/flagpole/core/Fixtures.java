package io.github.yashhkataria.flagpole.core;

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
import java.util.List;
import java.util.Map;

/** Test data: the demo flag from design section 3, and small builders for variations of it. */
public final class Fixtures {

  public static final String SALT = "s4lt";

  private Fixtures() {}

  /** {@code calc-multiply}, a boolean flag. */
  public static Flag demoFlag() {
    return booleanFlag("calc-multiply");
  }

  public static Flag booleanFlag(String key) {
    return new Flag(
        key,
        "Calculator multiplies instead of adding",
        Flag.TYPE_BOOLEAN,
        List.of(new Variation("off", BoolValue.FALSE), new Variation("on", BoolValue.TRUE)),
        SALT,
        false,
        3);
  }

  /** A string flag with variations {@code blue}, {@code green}, {@code red}. */
  public static Flag stringFlag() {
    return new Flag(
        "button-color",
        "",
        Flag.TYPE_STRING,
        List.of(
            new Variation("blue", new StringValue("#0000ff")),
            new Variation("green", new StringValue("#00ff00")),
            new Variation("red", new StringValue("#ff0000"))),
        SALT,
        false,
        1);
  }

  /** The dev configuration of the demo flag, exactly as in design section 3. */
  public static EnvironmentConfig demoConfig() {
    return new EnvironmentConfig(
        true,
        "off",
        Map.of("on", List.of("yash")),
        List.of(
            new Rule(
                "android-beta",
                "20% of Android users on app 5.0.0 or newer",
                List.of(
                    cond("platform", "in", "android"), cond("appVersion", "semverGte", "5.0.0")),
                rollout("on", 20_000, "off", 80_000)),
            new Rule(
                "gurugram-pilot",
                "Everyone within 10 km of Gurugram",
                List.of(cond("location", "withinRadiusKm", "28.4595", "77.0266", "10")),
                serve("on"))),
        serve("off"),
        7);
  }

  /** A config with only a fallthrough and the given rules. */
  public static EnvironmentConfig config(Serve fallthrough, Rule... rules) {
    return new EnvironmentConfig(true, "off", Map.of(), List.of(rules), fallthrough, 1);
  }

  public static Condition cond(String attribute, String operator, String... values) {
    return new Condition(attribute, operator, List.of(values), false);
  }

  public static Condition not(String attribute, String operator, String... values) {
    return new Condition(attribute, operator, List.of(values), true);
  }

  public static Rule rule(String id, Serve serve, Condition... conditions) {
    return new Rule(id, "", List.of(conditions), serve);
  }

  public static ServeVariation serve(String variation) {
    return new ServeVariation(variation);
  }

  /** A rollout from alternating variation keys and weights, bucketed by userId. */
  public static ServeRollout rollout(Object... variationsAndWeights) {
    List<WeightedVariation> list = new ArrayList<>();
    for (int i = 0; i < variationsAndWeights.length; i += 2) {
      list.add(
          new WeightedVariation(
              (String) variationsAndWeights[i], (Integer) variationsAndWeights[i + 1]));
    }
    return new ServeRollout(list, null);
  }

  /** A demo flag config with {@code count} rules that never match, then the given last rule. */
  public static EnvironmentConfig manyRules(int count, Rule last) {
    List<Rule> rules = new ArrayList<>();
    for (int i = 0; i < count - 1; i++) {
      rules.add(
          rule(
              "rule-" + i,
              serve("on"),
              cond("platform", "in", "p" + i, "q" + i),
              cond("country", "in", "ZZ")));
    }
    rules.add(last);
    return new EnvironmentConfig(true, "off", Map.of(), rules, serve("off"), 1);
  }
}
