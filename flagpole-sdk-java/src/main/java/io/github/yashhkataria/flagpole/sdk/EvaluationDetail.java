package io.github.yashhkataria.flagpole.sdk;

import io.github.yashhkataria.flagpole.core.model.Reason;

/**
 * A flag's value and why the caller got it.
 *
 * @param variationKey the served variation; null when {@code value} is the caller's default
 * @param reason e.g. {@code RULE_MATCH} with the rule's id; {@code FLAG_NOT_FOUND} also before the
 *     first download (see {@link FlagPoleClient#state()})
 * @param flagVersion the flag's version, or 0 if it wasn't found
 * @param configVersion the version of its configuration in this environment, or 0
 */
public record EvaluationDetail<T>(
    T value, String variationKey, Reason reason, int flagVersion, int configVersion) {}
