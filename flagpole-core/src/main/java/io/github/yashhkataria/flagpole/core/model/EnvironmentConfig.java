package io.github.yashhkataria.flagpole.core.model;

import java.util.List;
import java.util.Map;

/**
 * One flag's targeting in one environment (design section 3).
 *
 * @param enabled the kill switch: false serves {@code offVariation} to everyone
 * @param targets variation key → user ids served that variation, checked before rules
 * @param rules checked in order; the first whose conditions all match decides
 * @param fallthrough what everyone else gets
 * @param version incremented on every change to this configuration
 */
public record EnvironmentConfig(
    boolean enabled,
    String offVariation,
    Map<String, List<String>> targets,
    List<Rule> rules,
    Serve fallthrough,
    int version) {

  public EnvironmentConfig {
    targets = Lists.copy(targets);
    rules = Lists.copy(rules);
  }
}
