package io.github.yashhkataria.flagpole.core.operator;

import java.util.HashMap;
import java.util.Map;

/** The condition operators (design section 5). There is deliberately no regex operator. */
public enum Operator {
  IN("in", Family.EQUALITY),
  STARTS_WITH("startsWith", Family.STRING),
  ENDS_WITH("endsWith", Family.STRING),
  CONTAINS("contains", Family.STRING),
  LT("lt", Family.NUMBER),
  LTE("lte", Family.NUMBER),
  GT("gt", Family.NUMBER),
  GTE("gte", Family.NUMBER),
  SEMVER_EQ("semverEq", Family.SEMVER),
  SEMVER_LT("semverLt", Family.SEMVER),
  SEMVER_LTE("semverLte", Family.SEMVER),
  SEMVER_GT("semverGt", Family.SEMVER),
  SEMVER_GTE("semverGte", Family.SEMVER),
  WITHIN_RADIUS_KM("withinRadiusKm", Family.LOCATION);

  /** What kind of values an operator works on, which decides how its values are parsed. */
  public enum Family {
    /** {@code in}: strings, numbers or booleans; any number of values. */
    EQUALITY,
    /** Prefix, suffix and substring tests on strings; any number of values. */
    STRING,
    /** Numeric comparison with exactly one value. */
    NUMBER,
    /** SemVer precedence comparison with exactly one value. */
    SEMVER,
    /** Distance from a point: exactly three values, {@code [lat, lon, km]}. */
    LOCATION
  }

  private static final Map<String, Operator> BY_NAME = new HashMap<>();

  static {
    for (Operator op : values()) {
      BY_NAME.put(op.wireName, op);
    }
  }

  private final String wireName;
  private final Family family;

  Operator(String wireName, Family family) {
    this.wireName = wireName;
    this.family = family;
  }

  /** The name used in flag documents, e.g. {@code semverGte}. */
  public String wireName() {
    return wireName;
  }

  public Family family() {
    return family;
  }

  /** The operator with this name (case-sensitive), or null if there is none. */
  public static Operator fromName(String name) {
    return name == null ? null : BY_NAME.get(name);
  }

  /** True for an operator on one ordered value whose result follows from a comparison. */
  public boolean accepts(int comparison) {
    return switch (this) {
      case LT, SEMVER_LT -> comparison < 0;
      case LTE, SEMVER_LTE -> comparison <= 0;
      case GT, SEMVER_GT -> comparison > 0;
      case GTE, SEMVER_GTE -> comparison >= 0;
      case SEMVER_EQ -> comparison == 0;
      default -> throw new IllegalStateException(this + " is not a comparison");
    };
  }
}
