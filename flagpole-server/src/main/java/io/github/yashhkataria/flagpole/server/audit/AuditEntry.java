package io.github.yashhkataria.flagpole.server.audit;

import java.time.Instant;

/**
 * One line of a flag's history.
 *
 * @param env null when the change was to the flag itself, which affects every environment
 * @param fromVersion the version before the change; null when it created the flag
 * @param toVersion the version it made: of the configuration if {@code env} is set, of the flag
 *     otherwise
 */
public record AuditEntry(
    long id,
    Instant at,
    String actor,
    String requestId,
    String env,
    String action,
    Integer fromVersion,
    Integer toVersion) {}
