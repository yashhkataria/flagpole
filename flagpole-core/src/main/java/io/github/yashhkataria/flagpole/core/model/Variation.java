package io.github.yashhkataria.flagpole.core.model;

/** One possible value of a flag, e.g. {@code {key: "on", value: true}}. */
public record Variation(String key, FlagValue value) {}
