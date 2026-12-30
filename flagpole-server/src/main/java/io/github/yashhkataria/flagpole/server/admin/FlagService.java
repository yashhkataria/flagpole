package io.github.yashhkataria.flagpole.server.admin;

import io.github.yashhkataria.flagpole.core.FlagKeys;
import io.github.yashhkataria.flagpole.core.model.EnvironmentConfig;
import io.github.yashhkataria.flagpole.core.model.Flag;
import io.github.yashhkataria.flagpole.core.model.Serve.ServeVariation;
import io.github.yashhkataria.flagpole.core.model.Variation;
import io.github.yashhkataria.flagpole.core.validate.ValidationError;
import io.github.yashhkataria.flagpole.core.validate.Validator;
import io.github.yashhkataria.flagpole.json.FlagDocument;
import io.github.yashhkataria.flagpole.json.FlagJson;
import io.github.yashhkataria.flagpole.server.audit.AuditLog;
import io.github.yashhkataria.flagpole.server.audit.Change;
import io.github.yashhkataria.flagpole.server.store.ChangeEvents;
import io.github.yashhkataria.flagpole.server.store.FlagStore;
import io.github.yashhkataria.flagpole.server.store.FlagStore.FlagInEnvironment;
import io.github.yashhkataria.flagpole.server.store.ProjectStore;
import io.github.yashhkataria.flagpole.server.store.ProjectStore.Environment;
import io.github.yashhkataria.flagpole.server.store.ProjectStore.Project;
import io.github.yashhkataria.flagpole.server.web.ApiException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.UnaryOperator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Every change to a flag (design section 7). Each method is one transaction: lock the environments
 * it touches, check the version, validate, save, log the change event and the audit entry. Either
 * all of it happens or none of it.
 */
@Service
public class FlagService {

  /** A flag with every environment's configuration. */
  public record FlagView(Flag flag, Map<String, EnvironmentConfig> environments) {}

  /** What an import did, by flag key. */
  public record ImportResult(List<String> created, List<String> skipped) {}

  private static final Logger log = LoggerFactory.getLogger(FlagService.class);

  private final ProjectStore projects;
  private final FlagStore flags;
  private final ChangeEvents events;
  private final AuditLog audit;
  private final SecureRandom random = new SecureRandom();

  FlagService(ProjectStore projects, FlagStore flags, ChangeEvents events, AuditLog audit) {
    this.projects = projects;
    this.flags = flags;
    this.events = events;
    this.audit = audit;
  }

  // ----------------------------------------------------------------- projects

  /** Creates a project with the environments {@code dev} and {@code prod}. */
  @Transactional
  public Project createProject(Project project, Change change) {
    List<ValidationError> errors = new ArrayList<>();
    if (!FlagKeys.isValid(project.key())) {
      errors.add(new ValidationError("key", "must match ^[a-z0-9][a-z0-9-]{1,63}$"));
    }
    if (project.name().isBlank() || project.name().length() > 100) {
      errors.add(new ValidationError("name", "must be 1 to 100 characters"));
    }
    if (!errors.isEmpty()) {
      throw ApiException.invalid(errors);
    }
    if (!projects.insert(project)) {
      throw ApiException.conflict("project " + project.key() + " already exists");
    }
    projects.insertEnvironment(project.key(), new Environment("dev", "Development"));
    projects.insertEnvironment(project.key(), new Environment("prod", "Production"));
    audit.append(change, project.key(), null, null, "project.create", null, null);
    return project;
  }

  // ------------------------------------------------------------------ reading

  /** A flag with all its configurations, archived or not. */
  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public FlagView get(String project, String key) {
    return new FlagView(require(project, key), flags.configs(project, key));
  }

  /** A flag as it was at an earlier version, without its environments. */
  public Flag getVersion(String project, String key, int version) {
    return flags
        .findVersion(project, key, version)
        .orElseThrow(
            () ->
                ApiException.notFound("version " + version + " of flag " + key + " in " + project));
  }

  /** One environment's configuration as it was at an earlier version. */
  public EnvironmentConfig getConfigVersion(String project, String key, String env, int version) {
    return flags
        .findConfigVersion(project, key, env, version)
        .orElseThrow(
            () ->
                ApiException.notFound(
                    "version " + version + " of flag " + key + " in " + project + "/" + env));
  }

  /** Every flag that isn't archived, as documents that {@link #importAll} accepts. */
  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public List<FlagDocument> export(String project) {
    Map<String, Flag> byKey = new LinkedHashMap<>();
    Map<String, Map<String, EnvironmentConfig>> configs = new LinkedHashMap<>();
    for (Environment env : requireEnvironments(project)) {
      for (var f : flags.list(project, env.id())) {
        byKey.put(f.flag().key(), f.flag());
        configs.computeIfAbsent(f.flag().key(), k -> new TreeMap<>()).put(env.id(), f.config());
      }
    }
    return byKey.values().stream().map(f -> new FlagDocument(f, configs.get(f.key()))).toList();
  }

  public List<Environment> requireEnvironments(String project) {
    List<Environment> environments = projects.environments(project);
    if (environments.isEmpty()) {
      throw ApiException.notFound("project " + project);
    }
    return environments;
  }

  // ----------------------------------------------------------------- creating

  /** Creates a flag; 409 if the key is taken, even by an archived flag. */
  @Transactional
  public FlagView create(String project, FlagDocument document, Change change) {
    List<String> environments = lockAll(project);
    FlagView view = complete(document, environments);
    throwIfInvalid(check(view, environments));
    if (!flags.existing(project, List.of(view.flag().key())).isEmpty()) {
      throw ApiException.conflict(
          "flag " + view.flag().key() + " already exists (archived flags keep their key)");
    }
    insert(project, environments, List.of(view), "flag.create", change);
    return view;
  }

  /** Creates the flags that don't exist yet and skips the others; all or nothing if one is bad. */
  @Transactional
  public ImportResult importAll(String project, List<FlagDocument> documents, Change change) {
    List<String> environments = lockAll(project);
    List<FlagView> views = documents.stream().map(d -> complete(d, environments)).toList();
    List<ValidationError> errors = new ArrayList<>();
    for (int i = 0; i < views.size(); i++) {
      for (ValidationError e : check(views.get(i), environments)) {
        String at = "flags[" + i + "]";
        errors.add(new ValidationError(e.path().isEmpty() ? at : at + "." + e.path(), e.message()));
      }
    }
    Set<String> keys = new LinkedHashSet<>();
    for (int i = 0; i < views.size(); i++) {
      if (!keys.add(views.get(i).flag().key())) {
        errors.add(new ValidationError("flags[" + i + "].key", "appears twice in this import"));
      }
    }
    throwIfInvalid(errors);
    Set<String> skipped = flags.existing(project, keys);
    List<FlagView> missing = views.stream().filter(v -> !skipped.contains(v.flag().key())).toList();
    insert(project, environments, missing, "flag.import", change);
    return new ImportResult(
        missing.stream().map(v -> v.flag().key()).toList(),
        keys.stream().filter(skipped::contains).toList());
  }

  /** Fills in what a document may leave out: the salt and unlisted environments. */
  private FlagView complete(FlagDocument document, List<String> environments) {
    Flag f = document.flag();
    String salt = f.salt() == null ? newSalt() : f.salt();
    Flag flag = new Flag(f.key(), f.description(), f.type(), f.variations(), salt, false, 1);
    Map<String, EnvironmentConfig> configs = new LinkedHashMap<>();
    document.environments().forEach((env, c) -> configs.put(env, withVersion(c, 1)));
    // The first variation: "off" for a boolean flag. A flag without one fails validation.
    Variation first = f.variations().isEmpty() ? null : f.variations().getFirst();
    String off = first == null ? null : first.key();
    for (String env : environments) {
      configs.computeIfAbsent(
          env,
          e -> new EnvironmentConfig(false, off, Map.of(), List.of(), new ServeVariation(off), 1));
    }
    return new FlagView(flag, configs);
  }

  private static List<ValidationError> check(FlagView view, List<String> environments) {
    List<ValidationError> errors =
        new ArrayList<>(Validator.validate(view.flag(), view.environments()));
    view.environments()
        .forEach(
            (env, config) -> {
              if (!environments.contains(env)) {
                errors.add(new ValidationError("environments." + env, "unknown environment"));
              }
              checkSize(config, "environments." + env, errors);
            });
    return errors;
  }

  /**
   * Inserts flags with a fixed number of statements, so importing many doesn't hold the environment
   * locks (and block a kill switch) for one round trip after another.
   */
  private void insert(
      String project,
      List<String> environments,
      List<FlagView> views,
      String action,
      Change change) {
    if (views.isEmpty()) {
      return;
    }
    flags.insertAll(project, views.stream().map(FlagView::flag).toList());
    for (String env : environments) {
      List<FlagInEnvironment> inEnv =
          views.stream()
              .map(v -> new FlagInEnvironment(v.flag(), v.environments().get(env)))
              .toList();
      flags.insertConfigs(project, env, inEnv);
      events.upsertAll(project, env, inEnv);
    }
    List<String> keys = views.stream().map(v -> v.flag().key()).toList();
    audit.appendCreated(change, project, action, keys);
    keys.forEach(key -> logChange(project, key, null, action, change));
  }

  // ----------------------------------------------------------------- changing

  /**
   * Changes a flag's description or variations.
   *
   * @param patch gets the current flag and returns the new one; its version is set here
   */
  @Transactional
  public FlagView update(
      String project, String key, int expectedVersion, UnaryOperator<Flag> patch, Change change) {
    lockAll(project);
    Flag before = requireActive(project, key);
    if (before.version() != expectedVersion) {
      throw ApiException.versionConflict(expectedVersion, before.version());
    }
    Map<String, EnvironmentConfig> configs = flags.configs(project, key);
    Flag patched = patch.apply(before);
    if (patched.equals(before)) {
      return new FlagView(before, configs);
    }
    // Every environment is checked: a variation still in use can't be removed.
    throwIfInvalid(Validator.validate(patched, configs));
    Flag after = withVersion(patched, before.version() + 1);
    flags.update(project, after);
    configs.forEach((env, config) -> events.upsert(project, env, after, config));
    audit.append(change, project, key, null, "flag.update", before.version(), after.version());
    logChange(project, key, null, "flag.update", change);
    return new FlagView(after, configs);
  }

  /** Replaces one environment's configuration. */
  @Transactional
  public EnvironmentConfig updateConfig(
      String project,
      String key,
      String env,
      int expectedVersion,
      EnvironmentConfig config,
      Change change) {
    lock(project, env);
    Flag flag = requireActive(project, key);
    EnvironmentConfig before = flags.configs(project, key).get(env);
    if (before.version() != expectedVersion) {
      throw ApiException.versionConflict(expectedVersion, before.version());
    }
    List<ValidationError> errors = new ArrayList<>(Validator.validate(flag, config));
    checkSize(config, "", errors);
    throwIfInvalid(errors);
    return saveConfig(project, flag, env, before, config, "config.update", change);
  }

  /** The kill switch: turns a flag on or off in one environment, whatever its version. */
  @Transactional
  public EnvironmentConfig toggle(
      String project, String key, String env, boolean enabled, Change change) {
    lock(project, env);
    Flag flag = requireActive(project, key);
    EnvironmentConfig c = flags.configs(project, key).get(env);
    EnvironmentConfig after =
        new EnvironmentConfig(
            enabled, c.offVariation(), c.targets(), c.rules(), c.fallthrough(), c.version());
    return saveConfig(project, flag, env, c, after, "config.toggle", change);
  }

  private EnvironmentConfig saveConfig(
      String project,
      Flag flag,
      String env,
      EnvironmentConfig before,
      EnvironmentConfig config,
      String action,
      Change change) {
    if (withVersion(config, before.version()).equals(before)) {
      return before; // already in this state: no new version, event or audit entry
    }
    EnvironmentConfig after = withVersion(config, before.version() + 1);
    flags.updateConfig(project, flag.key(), env, after);
    events.upsert(project, env, flag, after);
    audit.append(change, project, flag.key(), env, action, before.version(), after.version());
    logChange(project, flag.key(), env, action, change);
    return after;
  }

  /** Archives a flag: SDKs stop seeing it, and its history and key are kept. */
  @Transactional
  public void archive(String project, String key, Change change) {
    List<String> environments = lockAll(project);
    Flag before = require(project, key);
    if (before.archived()) {
      return;
    }
    Flag after =
        new Flag(
            key,
            before.description(),
            before.type(),
            before.variations(),
            before.salt(),
            true,
            before.version() + 1);
    flags.update(project, after);
    environments.forEach(env -> events.delete(project, env, after));
    audit.append(change, project, key, null, "flag.archive", before.version(), after.version());
    logChange(project, key, null, "flag.archive", change);
  }

  // ------------------------------------------------------------------ helpers

  private List<String> lockAll(String project) {
    List<String> environments = projects.lockEnvironments(project);
    if (environments.isEmpty()) {
      throw ApiException.notFound("project " + project);
    }
    return environments;
  }

  private void lock(String project, String env) {
    if (!projects.lockEnvironment(project, env)) {
      throw ApiException.notFound("environment " + env + " in project " + project);
    }
  }

  private Flag require(String project, String key) {
    return flags
        .find(project, key)
        .orElseThrow(() -> ApiException.notFound("flag " + key + " in project " + project));
  }

  private Flag requireActive(String project, String key) {
    Flag flag = require(project, key);
    if (flag.archived()) {
      throw ApiException.conflict("flag " + key + " is archived");
    }
    return flag;
  }

  private static void throwIfInvalid(List<ValidationError> errors) {
    if (!errors.isEmpty()) {
      throw ApiException.invalid(errors);
    }
  }

  private static void checkSize(
      EnvironmentConfig config, String path, List<ValidationError> errors) {
    if (config != null && errors.isEmpty()) {
      int bytes = FlagJson.write(config).toString().getBytes(StandardCharsets.UTF_8).length;
      if (bytes > Validator.MAX_DOCUMENT_BYTES) {
        errors.add(
            new ValidationError(
                path, "is " + bytes + " bytes; the limit is " + Validator.MAX_DOCUMENT_BYTES));
      }
    }
  }

  private String newSalt() {
    byte[] bytes = new byte[16];
    random.nextBytes(bytes);
    return HexFormat.of().formatHex(bytes);
  }

  private static Flag withVersion(Flag f, int version) {
    return new Flag(
        f.key(), f.description(), f.type(), f.variations(), f.salt(), f.archived(), version);
  }

  private static EnvironmentConfig withVersion(EnvironmentConfig c, int version) {
    return c == null
        ? null
        : new EnvironmentConfig(
            c.enabled(), c.offVariation(), c.targets(), c.rules(), c.fallthrough(), version);
  }

  private static void logChange(
      String project, String flagKey, String env, String action, Change change) {
    log.atInfo()
        .addKeyValue("project", project)
        .addKeyValue("flag_key", flagKey)
        .addKeyValue("env", env == null ? "all" : env)
        .addKeyValue("action", action)
        .addKeyValue("actor", change.actor())
        .log("flag changed");
  }
}
