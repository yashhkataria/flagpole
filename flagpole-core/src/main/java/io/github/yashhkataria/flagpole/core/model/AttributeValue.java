package io.github.yashhkataria.flagpole.core.model;

/** A context attribute's value: one of a fixed set of shapes, so operators can switch over it. */
public sealed interface AttributeValue {

  /** A string, e.g. a platform or an app version. */
  record StringAttr(String value) implements AttributeValue {
    public StringAttr {
      if (value == null) {
        throw new IllegalArgumentException("value must not be null");
      }
    }
  }

  /** A finite number. */
  record NumberAttr(double value) implements AttributeValue {
    public NumberAttr {
      if (!Double.isFinite(value)) {
        throw new IllegalArgumentException("value must be finite: " + value);
      }
    }
  }

  /** A boolean. */
  record BoolAttr(boolean value) implements AttributeValue {}

  /** A point on Earth in decimal degrees. */
  record LocationAttr(double lat, double lon) implements AttributeValue {
    public LocationAttr {
      if (!isValid(lat, lon)) {
        throw new IllegalArgumentException("not a valid location: " + lat + ", " + lon);
      }
    }

    static boolean isValid(double lat, double lon) {
      return lat >= -90 && lat <= 90 && lon >= -180 && lon <= 180;
    }
  }
}
