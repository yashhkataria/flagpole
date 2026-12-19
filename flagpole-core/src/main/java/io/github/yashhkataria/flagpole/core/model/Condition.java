package io.github.yashhkataria.flagpole.core.model;

import java.util.List;

/**
 * One test on a context attribute, e.g. {@code platform in ["android"]}.
 *
 * @param operator the operator's name as written (e.g. {@code "semverGte"}); text, so an unknown
 *     one reaches the Validator with its path
 * @param values always strings, as in the JSON; operators parse them when the flag is prepared
 * @param negate inverts a match, but never turns a missing or wrongly typed attribute into one
 */
public record Condition(String attribute, String operator, List<String> values, boolean negate) {

  public Condition {
    values = Lists.copy(values);
  }
}
