package io.github.yashhkataria.flagpole.json;

import io.github.yashhkataria.flagpole.core.model.EnvironmentConfig;
import io.github.yashhkataria.flagpole.core.model.Flag;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A flag with its environments, as in a seed file or an export (design section 3).
 *
 * @param flag its salt is null when the document has none
 * @param environments environment id → configuration, only the ones the document lists
 */
public record FlagDocument(Flag flag, Map<String, EnvironmentConfig> environments) {

  public FlagDocument {
    environments = Collections.unmodifiableMap(new LinkedHashMap<>(environments));
  }
}
