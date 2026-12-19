package io.github.yashhkataria.flagpole.core.eval;

import io.github.yashhkataria.flagpole.core.model.AttributeValue;
import io.github.yashhkataria.flagpole.core.model.AttributeValue.BoolAttr;
import io.github.yashhkataria.flagpole.core.model.AttributeValue.LocationAttr;
import io.github.yashhkataria.flagpole.core.model.AttributeValue.NumberAttr;
import io.github.yashhkataria.flagpole.core.model.AttributeValue.StringAttr;
import io.github.yashhkataria.flagpole.core.model.Condition;
import io.github.yashhkataria.flagpole.core.model.EvalContext;
import io.github.yashhkataria.flagpole.core.operator.Geo;
import io.github.yashhkataria.flagpole.core.operator.Numbers;
import io.github.yashhkataria.flagpole.core.operator.Operator;
import io.github.yashhkataria.flagpole.core.operator.SemVer;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** A condition with its values parsed once (design section 4, "prepare once"). */
sealed interface ConditionMatcher {

  /** What a condition says about one attribute value. */
  enum Outcome {
    MATCH,
    NO_MATCH,
    /** Missing, or the wrong type for the operator: never a match, even negated. */
    INAPPLICABLE
  }

  Outcome test(AttributeValue value);

  /** Builds the matcher for a condition that passed validation. */
  static ConditionMatcher of(Condition c) {
    Operator op = Operator.fromName(c.operator());
    List<String> values = c.values();
    if (EvalContext.COUNTRY.equals(c.attribute())
        && (op.family() == Operator.Family.EQUALITY || op.family() == Operator.Family.STRING)) {
      values = values.stream().map(v -> v.toUpperCase(Locale.ROOT)).toList();
    }
    return switch (op.family()) {
      case EQUALITY -> In.of(values);
      case STRING -> new StringTest(op, values.toArray(String[]::new));
      case NUMBER -> new NumberCompare(op, Numbers.parse(values.get(0)));
      case SEMVER -> new SemVerCompare(op, SemVer.parse(values.get(0)));
      case LOCATION ->
          new WithinRadius(
              Numbers.parse(values.get(0)),
              Numbers.parse(values.get(1)),
              Numbers.parse(values.get(2)));
    };
  }

  private static Outcome of(boolean match) {
    return match ? Outcome.MATCH : Outcome.NO_MATCH;
  }

  /** {@code in}: strings by HashSet, numbers numerically, booleans as "true"/"false". */
  record In(Set<String> strings, double[] sortedNumbers, boolean hasTrue, boolean hasFalse)
      implements ConditionMatcher {

    static In of(List<String> values) {
      Set<String> strings = new HashSet<>(values);
      double[] numbers =
          values.stream()
              .map(Numbers::parse)
              .filter(n -> n != null)
              .mapToDouble(n -> n)
              .sorted()
              .toArray();
      return new In(
          Set.copyOf(strings), numbers, strings.contains("true"), strings.contains("false"));
    }

    @Override
    public Outcome test(AttributeValue value) {
      return switch (value) {
        case StringAttr(String s) -> ConditionMatcher.of(strings.contains(s));
        case NumberAttr(double n) ->
            ConditionMatcher.of(Arrays.binarySearch(sortedNumbers, n == 0.0 ? 0.0 : n) >= 0);
        case BoolAttr(boolean b) -> ConditionMatcher.of(b ? hasTrue : hasFalse);
        case LocationAttr l -> Outcome.INAPPLICABLE;
      };
    }
  }

  /** {@code startsWith}, {@code endsWith}, {@code contains}: any of the values. */
  record StringTest(Operator op, String[] values) implements ConditionMatcher {
    @Override
    public Outcome test(AttributeValue value) {
      if (!(value instanceof StringAttr(String s))) {
        return Outcome.INAPPLICABLE;
      }
      for (String v : values) {
        boolean hit =
            switch (op) {
              case STARTS_WITH -> s.startsWith(v);
              case ENDS_WITH -> s.endsWith(v);
              default -> s.contains(v);
            };
        if (hit) {
          return Outcome.MATCH;
        }
      }
      return Outcome.NO_MATCH;
    }
  }

  /** {@code lt}, {@code lte}, {@code gt}, {@code gte} against one number. */
  record NumberCompare(Operator op, double threshold) implements ConditionMatcher {
    @Override
    public Outcome test(AttributeValue value) {
      if (!(value instanceof NumberAttr(double n))) {
        return Outcome.INAPPLICABLE;
      }
      return ConditionMatcher.of(op.accepts(Double.compare(n == 0.0 ? 0.0 : n, threshold)));
    }
  }

  /** The semver operators against one version; an unparseable attribute is the wrong type. */
  record SemVerCompare(Operator op, SemVer target) implements ConditionMatcher {
    @Override
    public Outcome test(AttributeValue value) {
      if (!(value instanceof StringAttr(String s))) {
        return Outcome.INAPPLICABLE;
      }
      SemVer version = SemVer.parse(s);
      return version == null
          ? Outcome.INAPPLICABLE
          : ConditionMatcher.of(op.accepts(version.compareTo(target)));
    }
  }

  /** {@code withinRadiusKm}: haversine distance ≤ km (the boundary is inside). */
  record WithinRadius(double lat, double lon, double km) implements ConditionMatcher {
    @Override
    public Outcome test(AttributeValue value) {
      if (!(value instanceof LocationAttr(double aLat, double aLon))) {
        return Outcome.INAPPLICABLE;
      }
      return ConditionMatcher.of(Geo.distanceKm(lat, lon, aLat, aLon) <= km);
    }
  }
}
