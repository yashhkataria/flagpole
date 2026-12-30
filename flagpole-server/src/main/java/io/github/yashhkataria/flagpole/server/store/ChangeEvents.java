package io.github.yashhkataria.flagpole.server.store;

import io.github.yashhkataria.flagpole.core.model.EnvironmentConfig;
import io.github.yashhkataria.flagpole.core.model.Flag;
import io.github.yashhkataria.flagpole.json.FlagJson;
import io.github.yashhkataria.flagpole.server.store.FlagStore.FlagInEnvironment;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;

/** The numbered change log of each environment (design sections 7 and 8). */
@Repository
public class ChangeEvents {

  /**
   * An environment and the number of its latest change.
   *
   * @param db which database the number belongs to: a new one starts counting again
   */
  public record Head(String projectKey, String envId, String db, long sequence) {}

  /**
   * One change.
   *
   * @param payload the flag as SDKs receive it; null when it was archived
   */
  public record Event(long seq, String flagKey, String payload) {}

  private final JdbcClient jdbc;
  private final ApplicationEventPublisher publisher;

  ChangeEvents(JdbcClient jdbc, ApplicationEventPublisher publisher) {
    this.jdbc = jdbc;
    this.publisher = publisher;
  }

  /** Logs a flag's new state. The caller holds the environment's lock. */
  public void upsert(String project, String env, Flag flag, EnvironmentConfig config) {
    upsertAll(project, env, List.of(new FlagInEnvironment(flag, config)));
  }

  /** Logs the new state of several flags, in order, in one statement. */
  public void upsertAll(String project, String env, List<FlagInEnvironment> flags) {
    ArrayNode rows = JsonNodeFactory.instance.arrayNode();
    for (FlagInEnvironment f : flags) {
      rows.addObject()
          .put("n", rows.size())
          .put("key", f.flag().key())
          .put("kind", "upsert")
          .put("flag_version", f.flag().version())
          .put("config_version", f.config().version());
    }
    append(project, env, rows);
  }

  /** Logs that a flag was archived. The caller holds the environment's lock. */
  public void delete(String project, String env, Flag archived) {
    ArrayNode rows = JsonNodeFactory.instance.arrayNode();
    rows.addObject()
        .put("n", 1)
        .put("key", archived.key())
        .put("kind", "delete")
        .put("flag_version", archived.version());
    append(project, env, rows);
  }

  /** Takes the next {@code rows.size()} numbers and inserts row {@code n} with the n-th of them. */
  private void append(String project, String env, ArrayNode rows) {
    jdbc.sql(
            """
            WITH env AS (
              UPDATE environments SET sequence = sequence + ?
              WHERE project_key = ? AND env_id = ? RETURNING project_key, env_id, sequence)
            INSERT INTO change_events
              (project_key, env_id, seq, flag_key, kind, flag_version, config_version)
            SELECT env.project_key, env.env_id, env.sequence - ? + r.n, r.key, r.kind,
              r.flag_version, r.config_version
            FROM env, jsonb_to_recordset(CAST(? AS jsonb))
              AS r(n bigint, key text, kind text, flag_version int, config_version int)
            """)
        .params(rows.size(), project, env, rows.size(), rows.toString())
        .update();
    publisher.publishEvent(new ChangeLogged(project, env));
  }

  private static final String HEADS =
      "SELECT project_key, env_id, (SELECT id FROM database_identity) AS db, sequence"
          + " FROM environments";

  /** Every environment of every project with its latest sequence number. */
  public List<Head> heads() {
    return jdbc.sql(HEADS).query(Head.class).list();
  }

  /** One environment's latest sequence number; empty if there is no such environment. */
  public Optional<Head> head(String project, String env) {
    return jdbc.sql(HEADS + " WHERE project_key = ? AND env_id = ?")
        .params(project, env)
        .query(Head.class)
        .optional();
  }

  /**
   * Up to {@code limit} changes after {@code seq}, oldest first, each with the versions it made
   * current (not today's).
   */
  public List<Event> after(String project, String env, long seq, int limit) {
    return jdbc.sql(
            "SELECT e.seq, e.kind, "
                + FlagStore.FLAG_COLUMNS
                + ", cv.config, cv.version AS config_version FROM change_events e"
                + " JOIN flags f ON f.project_key = e.project_key AND f.flag_key = e.flag_key"
                + " JOIN flag_versions v ON v.project_key = e.project_key"
                + " AND v.flag_key = e.flag_key AND v.version = e.flag_version"
                + " LEFT JOIN flag_config_versions cv ON cv.project_key = e.project_key"
                + " AND cv.flag_key = e.flag_key AND cv.env_id = e.env_id"
                + " AND cv.version = e.config_version"
                + " WHERE e.project_key = ? AND e.env_id = ? AND e.seq > ?"
                + " ORDER BY e.seq LIMIT ?")
        .params(project, env, seq, limit)
        .query(
            (rs, i) -> {
              Flag flag = FlagStore.flag(rs);
              String payload =
                  "delete".equals(rs.getString("kind"))
                      ? null
                      : FlagJson.writeForSdk(flag, FlagStore.config(rs)).toString();
              return new Event(rs.getLong("seq"), flag.key(), payload);
            })
        .list();
  }

  /** Deletes up to {@code limit} changes older than {@code age}; returns how many. */
  public int deleteOlderThan(Duration age, int limit) {
    return jdbc.sql(
            """
            DELETE FROM change_events WHERE ctid IN (
              SELECT ctid FROM change_events
              WHERE created_at < now() - make_interval(secs => ?) LIMIT ?)
            """)
        .params(age.toSeconds(), limit)
        .update();
  }
}
