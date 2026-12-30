package io.github.yashhkataria.flagpole.server.audit;

import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** The audit log. {@link #append} runs in the caller's transaction, so no change goes unlogged. */
@Repository
public class AuditLog {

  private final JdbcClient jdbc;

  AuditLog(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Records a change; {@code flagKey}, {@code env} and the versions may be null (see the
   * migration).
   */
  public void append(
      Change change,
      String project,
      String flagKey,
      String env,
      String action,
      Integer fromVersion,
      Integer toVersion) {
    jdbc.sql(
            """
            INSERT INTO audit_log
              (actor, request_id, project_key, flag_key, env_id, action, from_version, to_version)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            """)
        .params(
            Arrays.asList(
                change.actor(),
                change.requestId(),
                project,
                flagKey,
                env,
                action,
                fromVersion,
                toVersion))
        .update();
  }

  /** Records the creation of several flags, all at version 1, in one statement. */
  public void appendCreated(
      Change change, String project, String action, Collection<String> flagKeys) {
    jdbc.sql(
            """
            INSERT INTO audit_log (actor, request_id, project_key, action, to_version, flag_key)
            SELECT ?, ?, ?, ?, 1, key FROM unnest(?) WITH ORDINALITY AS k(key, n) ORDER BY n
            """)
        .params(change.actor(), change.requestId(), project, action)
        .param(flagKeys.toArray(String[]::new))
        .update();
  }

  /** A flag's history, newest first, starting below entry {@code before}. */
  public List<AuditEntry> list(String project, String flagKey, long before, int limit) {
    return jdbc.sql(
            """
            SELECT id, at, actor, request_id, env_id, action, from_version, to_version
            FROM audit_log
            WHERE project_key = ? AND flag_key = ? AND id < ? ORDER BY id DESC LIMIT ?
            """)
        .params(project, flagKey, before, limit)
        .query(
            (rs, i) ->
                new AuditEntry(
                    rs.getLong("id"),
                    rs.getObject("at", OffsetDateTime.class).toInstant(),
                    rs.getString("actor"),
                    rs.getString("request_id"),
                    rs.getString("env_id"),
                    rs.getString("action"),
                    rs.getObject("from_version", Integer.class),
                    rs.getObject("to_version", Integer.class)))
        .list();
  }
}
