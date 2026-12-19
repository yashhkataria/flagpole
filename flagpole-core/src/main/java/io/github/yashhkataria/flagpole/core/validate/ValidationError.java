package io.github.yashhkataria.flagpole.core.validate;

/**
 * One problem in a flag document, e.g. {@code rules[1].conditions[0].operator: unknown operator
 * "regex"}.
 *
 * @param path where the problem is, in the document's own field names
 */
public record ValidationError(String path, String message) {

  @Override
  public String toString() {
    return path.isEmpty() ? message : path + ": " + message;
  }
}
