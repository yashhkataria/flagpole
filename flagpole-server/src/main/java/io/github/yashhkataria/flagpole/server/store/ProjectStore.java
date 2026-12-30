package io.github.yashhkataria.flagpole.server.store;

import java.util.List;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Projects and their environments (design section 7). */
@Repository
public class ProjectStore {

  /** A project: one application or team with its own flags. */
  public record Project(String key, String name) {}

  /** An environment of a project, e.g. {@code dev}. */
  public record Environment(String id, String name) {}

  private final JdbcClient jdbc;
  private final ApplicationEventPublisher publisher;

  ProjectStore(JdbcClient jdbc, ApplicationEventPublisher publisher) {
    this.jdbc = jdbc;
    this.publisher = publisher;
  }

  public List<Project> list() {
    return jdbc.sql("SELECT project_key AS key, name FROM projects ORDER BY key")
        .query(Project.class)
        .list();
  }

  /** Inserts the project; false if the key is taken. */
  public boolean insert(Project project) {
    return jdbc.sql("INSERT INTO projects (project_key, name) VALUES (?, ?) ON CONFLICT DO NOTHING")
            .params(project.key(), project.name())
            .update()
        == 1;
  }

  public void insertEnvironment(String project, Environment environment) {
    jdbc.sql("INSERT INTO environments (project_key, env_id, name) VALUES (?, ?, ?)")
        .params(project, environment.id(), environment.name())
        .update();
    publisher.publishEvent(
        new ChangeLogged(project, environment.id())); // SDKs can connect to it straight away
  }

  /** A project's environments; empty means the project doesn't exist. */
  public List<Environment> environments(String project) {
    return jdbc.sql(
            "SELECT env_id AS id, name FROM environments WHERE project_key = ? ORDER BY env_id")
        .param(project)
        .query(Environment.class)
        .list();
  }

  /**
   * Locks every environment of a project until the transaction ends, always in id order so two
   * writers can't deadlock. Returns their ids; empty means the project doesn't exist.
   */
  public List<String> lockEnvironments(String project) {
    return jdbc.sql(
            "SELECT env_id FROM environments WHERE project_key = ? ORDER BY env_id FOR UPDATE")
        .param(project)
        .query(String.class)
        .list();
  }

  /** Locks one environment until the transaction ends; false if it doesn't exist. */
  public boolean lockEnvironment(String project, String env) {
    return jdbc.sql(
            "SELECT env_id FROM environments WHERE project_key = ? AND env_id = ? FOR UPDATE")
        .params(project, env)
        .query(String.class)
        .optional()
        .isPresent();
  }
}
