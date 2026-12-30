package io.github.yashhkataria.flagpole.server.store;

import io.github.yashhkataria.flagpole.core.model.EnvironmentConfig;
import io.github.yashhkataria.flagpole.core.model.Flag;
import io.github.yashhkataria.flagpole.json.FlagJson;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;

/**
 * Flags and their configurations in Postgres. Every version is stored once and never changed;
 * {@code flags} and {@code flag_configs} say which one is current. The write methods expect the
 * caller to hold the locks of every environment they touch (see {@link
 * ProjectStore#lockEnvironments}).
 */
@Repository
public class FlagStore {

  /** A flag with one environment's configuration. */
  public record FlagInEnvironment(Flag flag, EnvironmentConfig config) {}

  /** What {@link #flag} reads, from {@code flags f} and {@code flag_versions v}. */
  static final String FLAG_COLUMNS =
      "f.flag_key, f.type, f.salt, v.version, v.description, v.variations, v.archived";

  private static final String CURRENT_FLAG =
      " FROM flags f JOIN flag_versions v USING (project_key, flag_key, version)";

  /** Adds {@code flag_configs c} and its current {@code flag_config_versions cv}. */
  private static final String WITH_CURRENT_CONFIG =
      " JOIN flag_configs c ON c.project_key = f.project_key AND c.flag_key = f.flag_key"
          + " JOIN flag_config_versions cv ON cv.project_key = c.project_key"
          + " AND cv.flag_key = c.flag_key AND cv.env_id = c.env_id AND cv.version = c.version";

  private final JdbcClient jdbc;

  FlagStore(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  // ------------------------------------------------------------------ reading

  /** The flag as it is now, archived or not. */
  public Optional<Flag> find(String project, String key) {
    return jdbc.sql(
            "SELECT " + FLAG_COLUMNS + CURRENT_FLAG + " WHERE f.project_key = ? AND f.flag_key = ?")
        .params(project, key)
        .query((rs, i) -> flag(rs))
        .optional();
  }

  /** The flag as it was at this version. */
  public Optional<Flag> findVersion(String project, String key, int version) {
    return jdbc.sql(
            "SELECT "
                + FLAG_COLUMNS
                + " FROM flags f JOIN flag_versions v USING (project_key, flag_key)"
                + " WHERE f.project_key = ? AND f.flag_key = ? AND v.version = ?")
        .params(project, key, version)
        .query((rs, i) -> flag(rs))
        .optional();
  }

  /** The configuration as it was at this version. */
  public Optional<EnvironmentConfig> findConfigVersion(
      String project, String key, String env, int version) {
    return jdbc.sql(
            """
            SELECT config, version AS config_version FROM flag_config_versions
            WHERE project_key = ? AND flag_key = ? AND env_id = ? AND version = ?
            """)
        .params(project, key, env, version)
        .query((rs, i) -> config(rs))
        .optional();
  }

  /** A flag's current configuration in every environment, by environment id. */
  public Map<String, EnvironmentConfig> configs(String project, String key) {
    Map<String, EnvironmentConfig> out = new LinkedHashMap<>();
    jdbc.sql(
            """
            SELECT env_id, config, version AS config_version
            FROM flag_configs JOIN flag_config_versions
              USING (project_key, flag_key, env_id, version)
            WHERE project_key = ? AND flag_key = ? ORDER BY env_id
            """)
        .params(project, key)
        .query(
            rs -> {
              out.put(rs.getString("env_id"), config(rs));
            });
    return out;
  }

  /** One flag in one environment, read in a single statement; archived or not. */
  public Optional<FlagInEnvironment> find(String project, String key, String env) {
    return jdbc.sql(
            "SELECT "
                + FLAG_COLUMNS
                + ", cv.config, cv.version AS config_version"
                + CURRENT_FLAG
                + WITH_CURRENT_CONFIG
                + " WHERE f.project_key = ? AND f.flag_key = ? AND c.env_id = ?")
        .params(project, key, env)
        .query((rs, i) -> new FlagInEnvironment(flag(rs), config(rs)))
        .optional();
  }

  /** Every flag that isn't archived, in one environment, by key. */
  public List<FlagInEnvironment> list(String project, String env) {
    return jdbc.sql(
            "SELECT "
                + FLAG_COLUMNS
                + ", cv.config, cv.version AS config_version"
                + CURRENT_FLAG
                + WITH_CURRENT_CONFIG
                + " WHERE f.project_key = ? AND c.env_id = ? AND NOT v.archived"
                + " ORDER BY f.flag_key")
        .params(project, env)
        .query((rs, i) -> new FlagInEnvironment(flag(rs), config(rs)))
        .list();
  }

  // ------------------------------------------------------------------ writing

  /** Which of these keys are taken, by active or archived flags. */
  public Set<String> existing(String project, Collection<String> keys) {
    return new HashSet<>(
        jdbc.sql("SELECT flag_key FROM flags WHERE project_key = ? AND flag_key = ANY(?)")
            .params(project, keys.toArray(String[]::new))
            .query(String.class)
            .list());
  }

  /** Inserts flags with their first version in one statement, however many there are. */
  public void insertAll(String project, List<Flag> flags) {
    ArrayNode rows = JsonNodeFactory.instance.arrayNode();
    for (Flag f : flags) {
      rows.add(FlagJson.flagFields(f).put("version", f.version()).put("archived", f.archived()));
    }
    jdbc.sql(
            """
            WITH r AS (
              SELECT * FROM jsonb_to_recordset(CAST(? AS jsonb))
                AS r(key text, type text, salt text, version int, description text,
                     variations jsonb, archived boolean)),
            f AS (
              INSERT INTO flags (project_key, flag_key, type, salt, version)
              SELECT ?, key, type, salt, version FROM r RETURNING project_key, flag_key)
            INSERT INTO flag_versions
              (project_key, flag_key, version, description, variations, archived)
            SELECT f.project_key, f.flag_key, r.version, r.description, r.variations, r.archived
            FROM r JOIN f ON f.flag_key = r.key
            """)
        .params(rows.toString(), project)
        .update();
  }

  /** Inserts each flag's first configuration in one environment, in one statement. */
  public void insertConfigs(String project, String env, List<FlagInEnvironment> flags) {
    ArrayNode rows = JsonNodeFactory.instance.arrayNode();
    for (FlagInEnvironment f : flags) {
      rows.addObject()
          .put("key", f.flag().key())
          .put("version", f.config().version())
          .set("config", FlagJson.write(f.config()));
    }
    jdbc.sql(
            """
            WITH r AS (
              SELECT * FROM jsonb_to_recordset(CAST(? AS jsonb))
                AS r(key text, version int, config jsonb)),
            c AS (
              INSERT INTO flag_configs (project_key, flag_key, env_id, version)
              SELECT ?, key, ?, version FROM r RETURNING project_key, flag_key, env_id)
            INSERT INTO flag_config_versions (project_key, flag_key, env_id, version, config)
            SELECT c.project_key, c.flag_key, c.env_id, r.version, r.config
            FROM r JOIN c ON c.flag_key = r.key
            """)
        .params(rows.toString(), project, env)
        .update();
  }

  /** Stores a flag's new version and makes it the current one. */
  public void update(String project, Flag flag) {
    jdbc.sql(
            """
            WITH v AS (
              INSERT INTO flag_versions
                (project_key, flag_key, version, description, variations, archived)
              VALUES (?, ?, ?, ?, CAST(? AS jsonb), ?) RETURNING project_key, flag_key, version)
            UPDATE flags f SET version = v.version FROM v
            WHERE f.project_key = v.project_key AND f.flag_key = v.flag_key
            """)
        .params(project, flag.key(), flag.version())
        .param(flag.description())
        .params(FlagJson.writeVariations(flag.variations()).toString(), flag.archived())
        .update();
  }

  /** Stores a configuration's new version and makes it the current one. */
  public void updateConfig(String project, String key, String env, EnvironmentConfig config) {
    jdbc.sql(
            """
            WITH v AS (
              INSERT INTO flag_config_versions (project_key, flag_key, env_id, version, config)
              VALUES (?, ?, ?, ?, CAST(? AS jsonb))
              RETURNING project_key, flag_key, env_id, version)
            UPDATE flag_configs c SET version = v.version FROM v
            WHERE c.project_key = v.project_key AND c.flag_key = v.flag_key AND c.env_id = v.env_id
            """)
        .params(project, key, env, config.version(), FlagJson.write(config).toString())
        .update();
  }

  // ------------------------------------------------------------------ mapping

  static Flag flag(ResultSet rs) throws SQLException {
    return new Flag(
        rs.getString("flag_key"),
        rs.getString("description"),
        rs.getString("type"),
        FlagJson.readVariations(FlagJson.parse(rs.getString("variations")), "variations"),
        rs.getString("salt"),
        rs.getBoolean("archived"),
        rs.getInt("version"));
  }

  static EnvironmentConfig config(ResultSet rs) throws SQLException {
    return FlagJson.readConfig(FlagJson.parse(rs.getString("config")), rs.getInt("config_version"));
  }
}
