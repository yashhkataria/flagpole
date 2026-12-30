package io.github.yashhkataria.flagpole.json;

import io.github.yashhkataria.flagpole.core.model.EnvironmentConfig;
import io.github.yashhkataria.flagpole.core.model.Flag;
import io.github.yashhkataria.flagpole.core.validate.ValidationError;
import java.util.List;

/**
 * One flag of an {@link SdkSnapshot}.
 *
 * @param problems why it couldn't be read; if not empty, {@code flag} and {@code config} hold only
 *     what could be, and mustn't be evaluated
 */
public record SdkFlag(Flag flag, EnvironmentConfig config, List<ValidationError> problems) {

  public SdkFlag {
    problems = List.copyOf(problems);
  }
}
