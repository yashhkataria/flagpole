package io.github.yashhkataria.flagpole.core.model;

import java.util.List;

/** A targeting rule: when all {@code conditions} match (AND), serve {@code serve}. */
public record Rule(String id, String description, List<Condition> conditions, Serve serve) {

  public Rule {
    conditions = Lists.copy(conditions);
  }
}
