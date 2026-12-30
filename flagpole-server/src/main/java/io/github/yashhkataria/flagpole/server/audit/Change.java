package io.github.yashhkataria.flagpole.server.audit;

/** Who is changing something, and in which request. */
public record Change(String actor, String requestId) {}
