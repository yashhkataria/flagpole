package io.github.yashhkataria.flagpole.json;

import io.github.yashhkataria.flagpole.core.validate.ValidationError;
import java.util.List;
import java.util.stream.Collectors;

/** The JSON doesn't have the expected shape. Carries every problem found, each with its path. */
public final class InvalidJsonException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  private final transient List<ValidationError> errors;

  public InvalidJsonException(List<ValidationError> errors) {
    super(errors.stream().map(ValidationError::toString).collect(Collectors.joining("; ")));
    this.errors = List.copyOf(errors);
  }

  public List<ValidationError> errors() {
    return errors;
  }
}
