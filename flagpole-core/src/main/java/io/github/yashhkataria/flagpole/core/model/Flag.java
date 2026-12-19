package io.github.yashhkataria.flagpole.core.model;

import java.util.List;

/**
 * A flag: the part shared by every environment (design section 3). Each environment's targeting
 * lives in an {@link EnvironmentConfig}.
 *
 * @param type {@value #TYPE_BOOLEAN} or {@value #TYPE_STRING}; kept as text so an unknown type
 *     reaches the Validator
 * @param salt random text mixed into bucketing (design section 6)
 * @param version incremented on every change to this flag
 */
public record Flag(
    String key,
    String description,
    String type,
    List<Variation> variations,
    String salt,
    boolean archived,
    int version) {

  public static final String TYPE_BOOLEAN = "boolean";
  public static final String TYPE_STRING = "string";

  public Flag {
    variations = Lists.copy(variations);
  }

  /** The variation with this key, or null. */
  public Variation variation(String variationKey) {
    for (Variation v : variations) {
      if (v != null && v.key() != null && v.key().equals(variationKey)) {
        return v;
      }
    }
    return null;
  }
}
