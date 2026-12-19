package io.github.yashhkataria.flagpole.core.model;

/** A variation's share of a rollout, in thousandths of a percent (20000 = 20%). */
public record WeightedVariation(String variation, int weight) {}
