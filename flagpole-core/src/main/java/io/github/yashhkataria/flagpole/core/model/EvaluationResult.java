package io.github.yashhkataria.flagpole.core.model;

/**
 * The answer to "what does this user get?".
 *
 * @param value the served value, or the caller's default
 * @param variationKey the served variation; null when the default was returned
 * @param flagVersion the flag's version, or 0 if the flag wasn't found
 * @param configVersion the environment configuration's version, or 0 if the flag wasn't found
 */
public record EvaluationResult(
    FlagValue value, String variationKey, Reason reason, int flagVersion, int configVersion) {

  /** True when the caller's default was returned (flag not found, or an error). */
  public boolean isDefault() {
    return variationKey == null;
  }
}
