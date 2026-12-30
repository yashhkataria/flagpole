package io.github.yashhkataria.flagpole.core.model;

import io.github.yashhkataria.flagpole.core.model.AttributeValue.BoolAttr;
import io.github.yashhkataria.flagpole.core.model.AttributeValue.LocationAttr;
import io.github.yashhkataria.flagpole.core.model.AttributeValue.NumberAttr;
import io.github.yashhkataria.flagpole.core.model.AttributeValue.StringAttr;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * Who a flag is evaluated for (design section 5): a user id and attributes. The attributes' names
 * belong to the app: FlagPole gives none of them a meaning. {@code userId} is the only name it
 * knows; it is also readable as an attribute, so rules and {@code bucketBy} can use it.
 */
public record EvalContext(String userId, Map<String, AttributeValue> attributes) {

  public static final String USER_ID = "userId";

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
   * Builds a context from the app's own names, spelled as in the flag's rules (upper and lower case
   * matter). Never throws: a value that is null or makes no sense (a latitude of 200, a NaN) is
   * left out, so conditions on it are false. An app must not fail because a device reported a bad
   * location. The name {@code userId} is taken: it is set by {@link EvalContext#builder}.
   */
  public static final class Builder {
    private final String userId;
    private final Map<String, AttributeValue> attributes = new HashMap<>();

    private Builder(String userId) {
      this.userId = userId;
    }

    /** Text, or a version such as {@code "5.12.0"}. Use text for long numeric ids too. */
    public Builder attribute(String name, String value) {
      return put(name, value == null ? null : new StringAttr(value));
    }

    /** A number; compared as a {@code double}, which is exact up to 15 digits. */
    public Builder attribute(String name, Number value) {
      boolean usable = value != null && Double.isFinite(value.doubleValue());
      return put(name, usable ? new NumberAttr(value.doubleValue()) : null);
    }

    public Builder attribute(String name, Boolean value) {
      return put(name, value == null ? null : new BoolAttr(value));
    }

    /** A place on Earth, in decimal degrees. */
    public Builder attribute(String name, Number latitude, Number longitude) {
      boolean usable =
          latitude != null
              && longitude != null
              && LocationAttr.isValid(latitude.doubleValue(), longitude.doubleValue());
      return put(
          name, usable ? new LocationAttr(latitude.doubleValue(), longitude.doubleValue()) : null);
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
