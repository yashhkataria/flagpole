package io.github.yashhkataria.flagpole.core.model;

import io.github.yashhkataria.flagpole.core.model.AttributeValue.BoolAttr;
import io.github.yashhkataria.flagpole.core.model.AttributeValue.LocationAttr;
import io.github.yashhkataria.flagpole.core.model.AttributeValue.NumberAttr;
import io.github.yashhkataria.flagpole.core.model.AttributeValue.StringAttr;
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Who a flag is evaluated for (design section 5): a user id and attributes. {@code userId} is also
 * readable as an attribute, so rules and {@code bucketBy} can name it; {@code country} is always
 * upper-cased.
 */
public record EvalContext(String userId, Map<String, AttributeValue> attributes) {

  public static final String USER_ID = "userId";
  public static final String APP_VERSION = "appVersion";
  public static final String PLATFORM = "platform";
  public static final String COUNTRY = "country";
  public static final String CITY = "city";
  public static final String LOCATION = "location";

  /** Built-in attributes whose values are strings. */
  public static final Set<String> STRING_ATTRIBUTES =
      Set.of(USER_ID, APP_VERSION, PLATFORM, COUNTRY, CITY);

  /** A context with no user and no attributes. */
  public static final EvalContext EMPTY = new EvalContext(null, Map.of());

  public EvalContext {
    var copy = new HashMap<String, AttributeValue>();
    if (attributes != null) {
      attributes.forEach(
          (name, value) -> {
            if (name != null && value != null && !USER_ID.equals(name)) {
              copy.put(name, value);
            }
          });
    }
    if (copy.get(COUNTRY) instanceof StringAttr(String country)) {
      copy.put(COUNTRY, new StringAttr(country.toUpperCase(Locale.ROOT)));
    }
    if (userId != null) {
      copy.put(USER_ID, new StringAttr(userId));
    }
    attributes = Collections.unmodifiableMap(copy);
  }

  /** The attribute's value, or null if the context doesn't have it. */
  public AttributeValue attribute(String name) {
    return attributes.get(name);
  }

  public static Builder builder(String userId) {
    return new Builder(userId);
  }

  /**
   * Builds a context; built-in attributes have their own setters. Never throws: a value that makes
   * no sense (a latitude of 200, a NaN) is left out, so conditions on it are false, as for any
   * missing attribute. An app must not fail because a device reported a bad location.
   */
  public static final class Builder {
    private final String userId;
    private final Map<String, AttributeValue> attributes = new HashMap<>();

    private Builder(String userId) {
      this.userId = userId;
    }

    public Builder appVersion(String v) {
      return attribute(APP_VERSION, v);
    }

    public Builder platform(String v) {
      return attribute(PLATFORM, v);
    }

    public Builder country(String v) {
      return attribute(COUNTRY, v);
    }

    public Builder city(String v) {
      return attribute(CITY, v);
    }

    public Builder location(double lat, double lon) {
      return put(LOCATION, LocationAttr.isValid(lat, lon) ? new LocationAttr(lat, lon) : null);
    }

    public Builder attribute(String name, String value) {
      return put(name, value == null ? null : new StringAttr(value));
    }

    public Builder attribute(String name, double value) {
      return put(name, Double.isFinite(value) ? new NumberAttr(value) : null);
    }

    public Builder attribute(String name, boolean value) {
      return put(name, new BoolAttr(value));
    }

    private Builder put(String name, AttributeValue value) {
      if (value == null) {
        attributes.remove(name);
      } else {
        attributes.put(name, value);
      }
      return this;
    }

    public EvalContext build() {
      return new EvalContext(userId, attributes);
    }
  }
}
