package io.github.yashhkataria.flagpole.server.admin;

import io.github.yashhkataria.flagpole.core.eval.Evaluator;
import io.github.yashhkataria.flagpole.core.model.EnvironmentConfig;
import io.github.yashhkataria.flagpole.core.model.EvalContext;
import io.github.yashhkataria.flagpole.core.model.EvaluationResult;
import io.github.yashhkataria.flagpole.core.model.Flag;
import io.github.yashhkataria.flagpole.core.model.Reason;
import io.github.yashhkataria.flagpole.core.validate.ValidationError;
import io.github.yashhkataria.flagpole.json.FlagDocument;
import io.github.yashhkataria.flagpole.json.FlagJson;
import io.github.yashhkataria.flagpole.json.InvalidJsonException;
import io.github.yashhkataria.flagpole.json.ObjectReader;
import io.github.yashhkataria.flagpole.json.ObjectReader.Problems;
import io.github.yashhkataria.flagpole.server.admin.FlagService.FlagView;
import io.github.yashhkataria.flagpole.server.admin.FlagService.ImportResult;
import io.github.yashhkataria.flagpole.server.audit.AuditEntry;
import io.github.yashhkataria.flagpole.server.audit.AuditLog;
import io.github.yashhkataria.flagpole.server.store.FlagStore;
import io.github.yashhkataria.flagpole.server.store.FlagStore.FlagInEnvironment;
import io.github.yashhkataria.flagpole.server.store.ProjectStore;
import io.github.yashhkataria.flagpole.server.store.ProjectStore.Environment;
import io.github.yashhkataria.flagpole.server.store.ProjectStore.Project;
import io.github.yashhkataria.flagpole.server.web.ApiException;
import io.github.yashhkataria.flagpole.server.web.Requests;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * The admin API (design section 9), used by the dashboard. Bodies are read as streams so their size
 * is bounded before they are parsed. Requiring a JSON content type on every write also means a
 * browser won't send one from another site without a preflight, which is never allowed.
 */
// AUTH: every method here needs a signed-in user with a role in the project (Phase 5A).
@RestController
@RequestMapping("/api/v1/projects")
class AdminController {

  private static final String JSON = MediaType.APPLICATION_JSON_VALUE;
  private static final String ACTOR = "X-Actor";
  private static final int MAX_AUDIT_PAGE = 200;

  /** One row of the flag list. */
  record FlagSummary(
      String key,
      String description,
      String type,
      int version,
      boolean enabled,
      int configVersion,
      int rules) {}

  private final FlagService service;
  private final ProjectStore projects;
  private final FlagStore flags;
  private final AuditLog audit;

  AdminController(FlagService service, ProjectStore projects, FlagStore flags, AuditLog audit) {
    this.service = service;
    this.projects = projects;
    this.flags = flags;
    this.audit = audit;
  }

  // ----------------------------------------------------------------- projects

  @GetMapping
  List<Project> projects() {
    return projects.list();
  }

  @PostMapping(consumes = JSON)
  @ResponseStatus(HttpStatus.CREATED)
  Project createProject(
      InputStream body, @RequestHeader(name = ACTOR, required = false) String actor)
      throws IOException {
    Problems problems = new Problems();
    ObjectReader in = object(body, problems, Set.of("key", "name"));
    Project project = new Project(in.requiredString("key"), in.requiredString("name"));
    problems.throwIfAny();
    return service.createProject(project, Requests.change(actor));
  }

  @GetMapping("/{project}/environments")
  List<Environment> environments(@PathVariable String project) {
    return service.requireEnvironments(project);
  }

  // -------------------------------------------------------------------- flags

  @GetMapping("/{project}/flags")
  List<FlagSummary> list(@PathVariable String project, @RequestParam String env) {
    requireEnvironment(project, env);
    return flags.list(project, env).stream()
        .map(
            f ->
                new FlagSummary(
                    f.flag().key(),
                    f.flag().description(),
                    f.flag().type(),
                    f.flag().version(),
                    f.config().enabled(),
                    f.config().version(),
                    f.config().rules().size()))
        .toList();
  }

  @PostMapping(path = "/{project}/flags", consumes = JSON)
  ResponseEntity<ObjectNode> create(
      @PathVariable String project,
      InputStream body,
      @RequestHeader(name = ACTOR, required = false) String actor)
      throws IOException {
    Flag flag = FlagJson.readFlag(Requests.json(body, Requests.MAX_BODY_BYTES));
    FlagView view =
        service.create(project, new FlagDocument(flag, Map.of()), Requests.change(actor));
    return ResponseEntity.created(
            URI.create("/api/v1/projects/" + project + "/flags/" + view.flag().key()))
        .eTag(etag(view.flag().version()))
        .body(json(view));
  }

  @GetMapping("/{project}/flags/{key}")
  ResponseEntity<ObjectNode> get(@PathVariable String project, @PathVariable String key) {
    return ok(service.get(project, key));
  }

  @PatchMapping(path = "/{project}/flags/{key}", consumes = JSON)
  ResponseEntity<ObjectNode> update(
      @PathVariable String project,
      @PathVariable String key,
      InputStream body,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @RequestHeader(name = ACTOR, required = false) String actor)
      throws IOException {
    int version = Requests.ifMatch(ifMatch);
    Problems problems = new Problems();
    ObjectReader in = object(body, problems, Set.of("description", "variations"));
    boolean newDescription = in.raw("description") != null; // null clears it
    String description = in.optionalString("description");
    problems.throwIfAny();
    var variations =
        in.has("variations") ? FlagJson.readVariations(in.raw("variations"), "variations") : null;
    return ok(
        service.update(
            project,
            key,
            version,
            f ->
                new Flag(
                    f.key(),
                    newDescription ? description : f.description(),
                    f.type(),
                    variations == null ? f.variations() : variations,
                    f.salt(),
                    f.archived(),
                    f.version()),
            Requests.change(actor)));
  }

  @DeleteMapping("/{project}/flags/{key}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void archive(
      @PathVariable String project,
      @PathVariable String key,
      @RequestHeader(name = ACTOR, required = false) String actor) {
    service.archive(project, key, Requests.change(actor));
  }

  // ----------------------------------------------------------- configurations

  @PutMapping(path = "/{project}/flags/{key}/environments/{env}", consumes = JSON)
  ResponseEntity<ObjectNode> updateConfig(
      @PathVariable String project,
      @PathVariable String key,
      @PathVariable String env,
      InputStream body,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @RequestHeader(name = ACTOR, required = false) String actor)
      throws IOException {
    int version = Requests.ifMatch(ifMatch);
    EnvironmentConfig config =
        FlagJson.readConfig(Requests.json(body, Requests.MAX_BODY_BYTES), version);
    return ok(service.updateConfig(project, key, env, version, config, Requests.change(actor)));
  }

  @PostMapping(path = "/{project}/flags/{key}/environments/{env}/toggle", consumes = JSON)
  ResponseEntity<ObjectNode> toggle(
      @PathVariable String project,
      @PathVariable String key,
      @PathVariable String env,
      InputStream body,
      @RequestHeader(name = ACTOR, required = false) String actor)
      throws IOException {
    Problems problems = new Problems();
    boolean enabled = object(body, problems, Set.of("enabled")).requiredBoolean("enabled");
    problems.throwIfAny();
    return ok(service.toggle(project, key, env, enabled, Requests.change(actor)));
  }

  // ------------------------------------------------------- history, evaluation

  @GetMapping("/{project}/flags/{key}/audit")
  List<AuditEntry> audit(
      @PathVariable String project,
      @PathVariable String key,
      @RequestParam(defaultValue = "50") int limit,
      @RequestParam(defaultValue = "" + Long.MAX_VALUE) long before) {
    if (limit < 1 || limit > MAX_AUDIT_PAGE) {
      throw ApiException.badRequest("limit must be from 1 to " + MAX_AUDIT_PAGE);
    }
    service.get(project, key); // 404 if there is no such flag
    return audit.list(project, key, before, limit);
  }

  /** A flag as it was at an earlier version. */
  @GetMapping("/{project}/flags/{key}/versions/{version}")
  ObjectNode version(
      @PathVariable String project, @PathVariable String key, @PathVariable int version) {
    return json(service.getVersion(project, key, version));
  }

  /** A configuration as it was at an earlier version; saving it again with PUT undoes changes. */
  @GetMapping("/{project}/flags/{key}/environments/{env}/versions/{version}")
  ObjectNode configVersion(
      @PathVariable String project,
      @PathVariable String key,
      @PathVariable String env,
      @PathVariable int version) {
    return json(service.getConfigVersion(project, key, env, version));
  }

  /** "Try it": reads Postgres, so it always sees the latest save. */
  @PostMapping(path = "/{project}/evaluate", consumes = JSON)
  ObjectNode evaluate(@PathVariable String project, InputStream body) throws IOException {
    Problems problems = new Problems();
    ObjectReader in = object(body, problems, Set.of("flagKey", "env", "context"));
    String flagKey = in.requiredString("flagKey");
    String env = in.requiredString("env");
    problems.throwIfAny();
    EvalContext context =
        in.has("context") ? FlagJson.readContext(in.raw("context"), "context") : EvalContext.EMPTY;
    requireEnvironment(project, env);
    FlagInEnvironment f =
        flags.find(project, flagKey, env).orElse(new FlagInEnvironment(null, null));
    return json(flagKey, Evaluator.evaluate(f.flag(), f.config(), context, null));
  }

  // -------------------------------------------------------- export and import

  @GetMapping("/{project}/export")
  ObjectNode export(@PathVariable String project) {
    ObjectNode out = JsonNodeFactory.instance.objectNode();
    ArrayNode list = out.putArray("flags");
    service.export(project).forEach(d -> list.add(FlagJson.write(d)));
    return out;
  }

  @PostMapping(path = "/{project}/import", consumes = JSON)
  ImportResult importAll(
      @PathVariable String project,
      InputStream body,
      @RequestHeader(name = ACTOR, required = false) String actor)
      throws IOException {
    Problems problems = new Problems();
    ObjectReader in =
        ObjectReader.of(
            Requests.json(body, Requests.MAX_IMPORT_BYTES), "", problems, Set.of("flags"));
    problems.throwIfAny();
    if (!in.has("flags")) {
      problems.add("flags", "is required");
    }
    List<FlagDocument> documents = new ArrayList<>();
    in.list(
        "flags",
        (node, path) -> {
          try {
            documents.add(FlagJson.readDocument(node));
          } catch (InvalidJsonException e) {
            for (ValidationError error : e.errors()) {
              problems.add(
                  error.path().isEmpty() ? path : path + "." + error.path(), error.message());
            }
          }
          return node;
        });
    problems.throwIfAny();
    return service.importAll(project, documents, Requests.change(actor));
  }

  // ------------------------------------------------------------------ helpers

  private static ObjectReader object(InputStream body, Problems problems, Set<String> fields)
      throws IOException {
    JsonNode node = Requests.json(body, Requests.MAX_BODY_BYTES);
    ObjectReader in = ObjectReader.of(node, "", problems, fields);
    if (in == null) {
      problems.throwIfAny();
    }
    return in;
  }

  private void requireEnvironment(String project, String env) {
    if (service.requireEnvironments(project).stream().noneMatch(e -> e.id().equals(env))) {
      throw ApiException.notFound("environment " + env + " in project " + project);
    }
  }

  private static String etag(int version) {
    return "\"" + version + "\"";
  }

  private static ResponseEntity<ObjectNode> ok(FlagView view) {
    return ResponseEntity.ok().eTag(etag(view.flag().version())).body(json(view));
  }

  private static ResponseEntity<ObjectNode> ok(EnvironmentConfig config) {
    return ResponseEntity.ok().eTag(etag(config.version())).body(json(config));
  }

  /** The configuration on its own can be sent back with PUT as it is. */
  private static ObjectNode json(EnvironmentConfig config) {
    ObjectNode out = JsonNodeFactory.instance.objectNode();
    out.put("version", config.version());
    out.set("config", FlagJson.write(config));
    return out;
  }

  private static ObjectNode json(Flag flag) {
    return FlagJson.flagFields(flag)
        .put("archived", flag.archived())
        .put("version", flag.version());
  }

  private static ObjectNode json(FlagView view) {
    ObjectNode out = json(view.flag());
    ObjectNode environments = out.putObject("environments");
    view.environments().forEach((env, config) -> environments.set(env, json(config)));
    return out;
  }

  private static ObjectNode json(String flagKey, EvaluationResult result) {
    ObjectNode out = JsonNodeFactory.instance.objectNode();
    out.put("flagKey", flagKey);
    out.set("value", FlagJson.write(result.value()));
    out.put("variation", result.variationKey());
    out.put("reason", result.reason().kind());
    switch (result.reason()) {
      case Reason.RuleMatch(String ruleId, int ruleIndex) ->
          out.put("ruleId", ruleId).put("ruleIndex", ruleIndex);
      case Reason.Error(var kind) -> out.put("error", kind.name());
      default -> {}
    }
    out.put("flagVersion", result.flagVersion());
    out.put("configVersion", result.configVersion());
    return out;
  }
}
