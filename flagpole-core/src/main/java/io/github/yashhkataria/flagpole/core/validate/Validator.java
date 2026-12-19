package io.github.yashhkataria.flagpole.core.validate;

import io.github.yashhkataria.flagpole.core.FlagKeys;
import io.github.yashhkataria.flagpole.core.model.Condition;
import io.github.yashhkataria.flagpole.core.model.EnvironmentConfig;
import io.github.yashhkataria.flagpole.core.model.EvalContext;
import io.github.yashhkataria.flagpole.core.model.Flag;
import io.github.yashhkataria.flagpole.core.model.FlagValue.BoolValue;
import io.github.yashhkataria.flagpole.core.model.Rule;
import io.github.yashhkataria.flagpole.core.model.Serve;
import io.github.yashhkataria.flagpole.core.model.Serve.ServeRollout;
import io.github.yashhkataria.flagpole.core.model.Serve.ServeVariation;
import io.github.yashhkataria.flagpole.core.model.Variation;
import io.github.yashhkataria.flagpole.core.model.WeightedVariation;
import io.github.yashhkataria.flagpole.core.operator.Numbers;
import io.github.yashhkataria.flagpole.core.operator.Operator;
import io.github.yashhkataria.flagpole.core.operator.SemVer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Structural checks and limits for flags (design sections 3 and 5). Returns every problem found,
 * each with a path; never throws. The 256 KB document limit is checked by the server on the raw
 * JSON, since core never sees bytes.
 */
public final class Validator {

  public static final int MAX_RULES = 100;
  public static final int MAX_CONDITIONS_PER_RULE = 20;
  public static final int MAX_VALUES_PER_CONDITION = 10_000;
  public static final int MAX_TARGETS_PER_VARIATION = 1_000;
  public static final int MAX_DOCUMENT_BYTES = 256 * 1024;

  /** Reporting stops after this many errors, so a huge bad document gives a readable answer. */
  public static final int MAX_ERRORS = 100;

  private static final Pattern VARIATION_KEY = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9_-]{0,63}$");

  private Validator() {}

  /** Checks the parts shared by every environment. */
  public static List<ValidationError> validate(Flag flag) {
    Errors errors = new Errors("");
    checkFlag(flag, errors);
    return errors.list();
  }

  /**
   * Checks one environment's configuration against its flag. Paths are relative to the
   * configuration (e.g. {@code rules[0].serve.variation}); flag-level problems aren't repeated.
   */
  public static List<ValidationError> validate(Flag flag, EnvironmentConfig config) {
    Errors errors = new Errors("");
    checkConfig(flag, config, errors);
    return errors.list();
  }

  /**
   * Checks a flag and all its environments, as in a flag document: environment paths start with
   * {@code environments.<env>.}.
   */
  public static List<ValidationError> validate(
      Flag flag, Map<String, EnvironmentConfig> environments) {
    Errors errors = new Errors("");
    checkFlag(flag, errors);
    if (flag != null && environments != null) {
      for (var entry : environments.entrySet()) {
        checkConfig(flag, entry.getValue(), errors.at("environments." + entry.getKey()));
      }
    }
    return errors.list();
  }

  // ------------------------------------------------------------------ flag

  private static void checkFlag(Flag flag, Errors e) {
    if (flag == null) {
      e.add("", "flag is missing");
      return;
    }
    if (!FlagKeys.isValid(flag.key())) {
      e.add("key", "must match ^[a-z0-9][a-z0-9-]{1,63}$, got " + quote(flag.key()));
    }
    if (flag.salt() == null || flag.salt().isBlank()) {
      e.add("salt", "must not be empty");
    }
    if (flag.version() < 0) {
      e.add("version", "must not be negative");
    }
    String type = flag.type();
    boolean knownType = Flag.TYPE_BOOLEAN.equals(type) || Flag.TYPE_STRING.equals(type);
    if (!knownType) {
      e.add("type", "unknown type " + quote(type) + "; use \"boolean\" or \"string\"");
    }
    List<Variation> variations = flag.variations();
    if (variations.size() < 2) {
      e.add("variations", "a flag needs at least 2 variations");
    }
    Set<String> keys = new HashSet<>();
    for (int i = 0; i < variations.size(); i++) {
      Errors at = e.at("variations[" + i + "]");
      Variation v = variations.get(i);
      if (v == null) {
        at.add("", "must not be null");
        continue;
      }
      if (v.key() == null || !VARIATION_KEY.matcher(v.key()).matches()) {
        at.add("key", "must match ^[A-Za-z0-9][A-Za-z0-9_-]{0,63}$, got " + quote(v.key()));
      } else if (!keys.add(v.key())) {
        at.add("key", "duplicate variation key " + quote(v.key()));
      }
      if (v.value() == null) {
        at.add("value", "must not be null");
      } else if (knownType && !v.value().typeName().equals(type)) {
        at.add("value", "a " + type + " flag can't have a " + v.value().typeName() + " value");
      }
    }
    if (Flag.TYPE_BOOLEAN.equals(type) && !isOffOn(variations)) {
      e.add("variations", "a boolean flag has exactly [{off: false}, {on: true}], in that order");
    }
  }

  private static boolean isOffOn(List<Variation> variations) {
    return variations.size() == 2
        && new Variation("off", BoolValue.FALSE).equals(variations.get(0))
        && new Variation("on", BoolValue.TRUE).equals(variations.get(1));
  }

  // ---------------------------------------------------------------- config

  private static void checkConfig(Flag flag, EnvironmentConfig config, Errors e) {
    if (config == null) {
      e.add("", "configuration is missing");
      return;
    }
    if (flag == null) {
      e.add("", "flag is missing");
      return;
    }
    if (config.version() < 0) {
      e.add("version", "must not be negative");
    }
    checkVariationRef(flag, config.offVariation(), e.at("offVariation"));
    checkTargets(flag, config.targets(), e.at("targets"));

    List<Rule> rules = config.rules();
    if (rules.size() > MAX_RULES) {
      e.add("rules", "at most " + MAX_RULES + " rules, got " + rules.size());
    }
    Set<String> ruleIds = new HashSet<>();
    for (int i = 0; i < rules.size(); i++) {
      checkRule(flag, rules.get(i), ruleIds, e.at("rules[" + i + "]"));
    }

    if (config.fallthrough() == null) {
      e.add("fallthrough", "must not be null");
    } else {
      checkServe(flag, config.fallthrough(), e.at("fallthrough"));
    }
  }

  private static void checkTargets(Flag flag, Map<String, List<String>> targets, Errors e) {
    Map<String, String> seen = new HashMap<>();
    for (var entry : targets.entrySet()) {
      String variation = entry.getKey();
      Errors at = e.at(String.valueOf(variation));
      if (flag.variation(variation) == null) {
        at.add("", "unknown variation " + quote(variation));
      }
      List<String> users = entry.getValue() == null ? List.of() : entry.getValue();
      if (users.size() > MAX_TARGETS_PER_VARIATION) {
        at.add(
            "",
            "at most " + MAX_TARGETS_PER_VARIATION + " users per variation, got " + users.size());
      }
      for (int i = 0; i < users.size(); i++) {
        String user = users.get(i);
        if (user == null || user.isEmpty()) {
          at.add("[" + i + "]", "user id must not be empty");
          continue;
        }
        String earlier = seen.putIfAbsent(user, variation);
        if (earlier != null && !earlier.equals(variation)) {
          at.add(
              "[" + i + "]",
              "user " + quote(user) + " is already targeted at variation " + quote(earlier));
        }
      }
    }
  }

  private static void checkRule(Flag flag, Rule rule, Set<String> ruleIds, Errors e) {
    if (rule == null) {
      e.add("", "must not be null");
      return;
    }
    if (!FlagKeys.isValid(rule.id())) {
      e.add("id", "must match ^[a-z0-9][a-z0-9-]{1,63}$, got " + quote(rule.id()));
    } else if (!ruleIds.add(rule.id())) {
      e.add("id", "duplicate rule id " + quote(rule.id()));
    }
    List<Condition> conditions = rule.conditions();
    if (conditions.size() > MAX_CONDITIONS_PER_RULE) {
      e.add(
          "conditions",
          "at most " + MAX_CONDITIONS_PER_RULE + " conditions per rule, got " + conditions.size());
    }
    for (int i = 0; i < conditions.size(); i++) {
      checkCondition(conditions.get(i), e.at("conditions[" + i + "]"));
    }
    if (rule.serve() == null) {
      e.add("serve", "must not be null");
    } else {
      checkServe(flag, rule.serve(), e.at("serve"));
    }
  }

  private static void checkCondition(Condition c, Errors e) {
    if (c == null) {
      e.add("", "must not be null");
      return;
    }
    String attribute = c.attribute();
    if (attribute == null || attribute.isBlank()) {
      e.add("attribute", "must not be empty");
    }
    Operator op = Operator.fromName(c.operator());
    if (op == null) {
      e.add("operator", "unknown operator " + quote(c.operator()));
      return;
    }
    List<String> values = c.values();
    if (values.size() > MAX_VALUES_PER_CONDITION) {
      e.add(
          "values",
          "at most " + MAX_VALUES_PER_CONDITION + " values per condition, got " + values.size());
      return;
    }
    for (int i = 0; i < values.size(); i++) {
      if (values.get(i) == null) {
        e.add("values[" + i + "]", "must not be null");
        return;
      }
    }
    checkAttributeFits(attribute, op, e);
    switch (op.family()) {
      case EQUALITY, STRING -> {
        if (values.isEmpty()) {
          e.add("values", c.operator() + " needs at least 1 value");
        }
      }
      case NUMBER -> {
        if (exactly(1, values, c.operator(), e) && Numbers.parse(values.get(0)) == null) {
          e.add("values[0]", "not a number: " + quote(values.get(0)));
        }
      }
      case SEMVER -> {
        if (exactly(1, values, c.operator(), e) && SemVer.parse(values.get(0)) == null) {
          e.add("values[0]", "not a SemVer 2.0 version: " + quote(values.get(0)));
        }
      }
      case LOCATION -> {
        if (exactly(3, values, "withinRadiusKm (lat, lon, km)", e)) {
          checkRange(values.get(0), -90, 90, "latitude", e.at("values[0]"));
          checkRange(values.get(1), -180, 180, "longitude", e.at("values[1]"));
          Double km = Numbers.parse(values.get(2));
          if (km == null || km <= 0) {
            e.add(
                "values[2]", "radius must be a number of km above 0, got " + quote(values.get(2)));
          }
        }
      }
    }
  }

  /** Built-in attributes have known types; an operator that can never match them is an error. */
  private static void checkAttributeFits(String attribute, Operator op, Errors e) {
    if (attribute == null) {
      return; // already reported; Set.of(...).contains(null) would throw
    }
    boolean location = EvalContext.LOCATION.equals(attribute);
    boolean builtInString = EvalContext.STRING_ATTRIBUTES.contains(attribute);
    if (location && op != Operator.WITHIN_RADIUS_KM) {
      e.add("operator", op.wireName() + " can't apply to location; use withinRadiusKm");
    } else if (op == Operator.WITHIN_RADIUS_KM && builtInString) {
      e.add("operator", "withinRadiusKm needs a location, but " + attribute + " is a string");
    } else if (op.family() == Operator.Family.NUMBER && builtInString) {
      String hint = EvalContext.APP_VERSION.equals(attribute) ? "; use the semver operators" : "";
      e.add(
          "operator", op.wireName() + " needs a number, but " + attribute + " is a string" + hint);
    }
  }

  private static boolean exactly(int n, List<String> values, String what, Errors e) {
    if (values.size() != n) {
      e.add("values", what + " needs exactly " + n + " value" + (n == 1 ? "" : "s"));
      return false;
    }
    return true;
  }

  private static void checkRange(String text, double min, double max, String what, Errors e) {
    Double v = Numbers.parse(text);
    if (v == null || v < min || v > max) {
      e.add(
          "",
          what
              + " must be a number from "
              + (int) min
              + " to "
              + (int) max
              + ", got "
              + quote(text));
    }
  }

  private static void checkServe(Flag flag, Serve serve, Errors e) {
    switch (serve) {
      case ServeVariation(String variation) ->
          checkVariationRef(flag, variation, e.at("variation"));
      case ServeRollout rollout -> checkRollout(flag, rollout, e);
    }
  }

  private static void checkRollout(Flag flag, ServeRollout rollout, Errors e) {
    List<WeightedVariation> weights = rollout.rollout();
    if (weights.isEmpty()) {
      e.add("rollout", "must not be empty");
    }
    long sum = 0;
    boolean allPresent = true;
    Set<String> seen = new HashSet<>();
    for (int i = 0; i < weights.size(); i++) {
      Errors at = e.at("rollout[" + i + "]");
      WeightedVariation w = weights.get(i);
      if (w == null) {
        at.add("", "must not be null");
        allPresent = false;
        continue;
      }
      checkVariationRef(flag, w.variation(), at.at("variation"));
      if (w.variation() != null && !seen.add(w.variation())) {
        at.add("variation", "variation " + quote(w.variation()) + " appears twice");
      }
      if (w.weight() < 0 || w.weight() > ServeRollout.TOTAL_WEIGHT) {
        at.add("weight", "must be from 0 to " + ServeRollout.TOTAL_WEIGHT + ", got " + w.weight());
        allPresent = false;
      }
      sum += w.weight();
    }
    if (allPresent && !weights.isEmpty() && sum != ServeRollout.TOTAL_WEIGHT) {
      e.add("rollout", "weights must sum to " + ServeRollout.TOTAL_WEIGHT + " (100%), got " + sum);
    }
    String bucketBy = rollout.bucketBy();
    if (bucketBy != null && bucketBy.isBlank()) {
      e.add("bucketBy", "must not be empty; leave it out to bucket by userId");
    } else if (EvalContext.LOCATION.equals(bucketBy)) {
      e.add("bucketBy", "must name a string attribute, but location is a location");
    }
  }

  private static void checkVariationRef(Flag flag, String variation, Errors e) {
    if (variation == null) {
      e.add("", "must name a variation");
    } else if (flag.variation(variation) == null) {
      e.add("", "unknown variation " + quote(variation));
    }
  }

  private static String quote(String s) {
    return s == null ? "null" : "\"" + s + "\"";
  }

  /** Collects errors under a path prefix, up to {@link #MAX_ERRORS}. */
  private static final class Errors {
    private final String prefix;
    private final List<ValidationError> sink;

    Errors(String prefix) {
      this(prefix, new ArrayList<>());
    }

    private Errors(String prefix, List<ValidationError> sink) {
      this.prefix = prefix;
      this.sink = sink;
    }

    Errors at(String segment) {
      return new Errors(join(prefix, segment), sink);
    }

    void add(String segment, String message) {
      if (sink.size() < MAX_ERRORS) {
        sink.add(new ValidationError(join(prefix, segment), message));
      } else if (sink.size() == MAX_ERRORS) {
        sink.add(new ValidationError("", "too many errors; stopped after " + MAX_ERRORS));
      }
    }

    List<ValidationError> list() {
      return List.copyOf(sink);
    }

    private static String join(String a, String b) {
      if (a.isEmpty()) {
        return b;
      }
      if (b.isEmpty()) {
        return a;
      }
      return b.startsWith("[") ? a + b : a + "." + b;
    }
  }
}
