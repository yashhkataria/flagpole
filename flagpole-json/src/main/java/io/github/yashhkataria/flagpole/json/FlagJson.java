package io.github.yashhkataria.flagpole.json;

import io.github.yashhkataria.flagpole.core.model.AttributeValue;
import io.github.yashhkataria.flagpole.core.model.AttributeValue.BoolAttr;
import io.github.yashhkataria.flagpole.core.model.AttributeValue.LocationAttr;
import io.github.yashhkataria.flagpole.core.model.AttributeValue.NumberAttr;
import io.github.yashhkataria.flagpole.core.model.AttributeValue.StringAttr;
import io.github.yashhkataria.flagpole.core.model.Condition;
import io.github.yashhkataria.flagpole.core.model.EnvironmentConfig;
import io.github.yashhkataria.flagpole.core.model.EvalContext;
import io.github.yashhkataria.flagpole.core.model.Flag;
import io.github.yashhkataria.flagpole.core.model.FlagValue;
import io.github.yashhkataria.flagpole.core.model.FlagValue.BoolValue;
import io.github.yashhkataria.flagpole.core.model.FlagValue.StringValue;
import io.github.yashhkataria.flagpole.core.model.Rule;
import io.github.yashhkataria.flagpole.core.model.Serve;
import io.github.yashhkataria.flagpole.core.model.Serve.ServeRollout;
import io.github.yashhkataria.flagpole.core.model.Serve.ServeVariation;
import io.github.yashhkataria.flagpole.core.model.Variation;
import io.github.yashhkataria.flagpole.core.model.WeightedVariation;
import io.github.yashhkataria.flagpole.core.validate.ValidationError;
import io.github.yashhkataria.flagpole.json.ObjectReader.Problems;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * The flag model as JSON (design section 3). Reading checks the shape (field names and types) and
 * reports every problem with its path; whether the content makes sense is the Validator's job.
 * Versions are not part of a configuration's JSON, so they are passed alongside it.
 */
public final class FlagJson {

  private static final JsonMapper MAPPER =
      JsonMapper.builder()
          .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .build();
  private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

  private static final Set<String> FLAG_FIELDS =
      Set.of("key", "description", "type", "variations", "salt");
  private static final Set<String> DOCUMENT_FIELDS =
      Set.of("key", "description", "type", "variations", "salt", "environments");
  private static final Set<String> CONFIG_FIELDS =
      Set.of("enabled", "offVariation", "targets", "rules", "fallthrough");

  private FlagJson() {}

  // ------------------------------------------------------------- parsing text

  /** Parses JSON text; {@link InvalidJsonException} if it isn't JSON. */
  public static JsonNode parse(byte[] json) {
    try {
      return orMissing(MAPPER.readTree(json));
    } catch (JacksonException e) {
      throw notJson(e);
    }
  }

  /** Parses JSON text; {@link InvalidJsonException} if it isn't JSON. */
  public static JsonNode parse(String json) {
    try {
      return orMissing(MAPPER.readTree(json));
    } catch (JacksonException e) {
      throw notJson(e);
    }
  }

  private static JsonNode orMissing(JsonNode node) {
    if (node == null || node.isMissingNode()) {
      throw new InvalidJsonException(List.of(new ValidationError("", "the JSON is empty")));
    }
    return node;
  }

  private static InvalidJsonException notJson(JacksonException e) {
    var at = e.getLocation();
    String where =
        at == null ? "" : " (line " + at.getLineNr() + ", column " + at.getColumnNr() + ")";
    return new InvalidJsonException(
        List.of(new ValidationError("", "not valid JSON: " + e.getOriginalMessage() + where)));
  }

  // ------------------------------------------------------------------ reading

  /** A flag document: a seed file, or one element of an export. */
  public static FlagDocument readDocument(JsonNode node) {
    Problems problems = new Problems();
    ObjectReader in = ObjectReader.of(node, "", problems, DOCUMENT_FIELDS);
    if (in == null) {
      problems.throwIfAny();
    }
    Flag flag = flag(in);
    Map<String, EnvironmentConfig> environments =
        in.map("environments", (n, path) -> config(n, path, problems, 0));
    problems.throwIfAny();
    return new FlagDocument(flag, environments);
  }

  /** A flag without environments (the body that creates a flag). Version 0, not archived. */
  public static Flag readFlag(JsonNode node) {
    Problems problems = new Problems();
    ObjectReader in = ObjectReader.of(node, "", problems, FLAG_FIELDS);
    Flag flag = in == null ? null : flag(in);
    problems.throwIfAny();
    return flag;
  }

  /** One environment's configuration. */
  public static EnvironmentConfig readConfig(JsonNode node, int version) {
    Problems problems = new Problems();
    EnvironmentConfig config = config(node, "", problems, version);
    problems.throwIfAny();
    return config;
  }

  /** A list of variations; {@code path} is where it sits in the caller's document. */
  public static List<Variation> readVariations(JsonNode node, String path) {
    Problems problems = new Problems();
    List<Variation> list =
        ObjectReader.elements(node, path, problems, (n, p) -> variation(n, p, problems));
    problems.throwIfAny();
    return list;
  }

  /** An evaluation context: {@code {userId, attributes}}. */
  public static EvalContext readContext(JsonNode node, String path) {
    Problems problems = new Problems();
    ObjectReader in = ObjectReader.of(node, path, problems, Set.of("userId", "attributes"));
    if (in == null) {
      problems.throwIfAny();
    }
    String userId = in.optionalString("userId");
    Map<String, AttributeValue> attributes =
        in.map("attributes", (n, p) -> attribute(n, p, problems));
    problems.throwIfAny();
    return new EvalContext(userId, attributes);
  }

  /**
   * What an SDK downloads. Tolerant where the other readers are strict, because an app can't be
   * upgraded together with the server: fields it doesn't know are skipped, and a flag it can't read
   * is returned with its problems, so only that flag falls back to the app's default.
   *
   * @throws InvalidJsonException if there is no list of flags at all
   */
  public static SdkSnapshot readSnapshot(byte[] json) {
    JsonNode root = parse(json);
    JsonNode seq = root.get("seq");
    JsonNode list = root.get("flags");
    if (seq == null || !seq.canConvertToLong() || list == null || !list.isArray()) {
      throw new InvalidJsonException(
          List.of(new ValidationError("", "not a flag snapshot: needs \"seq\" and \"flags\"")));
    }
    List<SdkFlag> flags = new ArrayList<>(list.size());
    for (JsonNode node : list) {
      JsonNode key = node.get("key");
      if (key != null && key.isString()) { // without a key no app can ask for it
        flags.add(sdkFlag(key.stringValue(), node));
      }
    }
    JsonNode db = root.get("db");
    return new SdkSnapshot(
        db != null && db.isString() ? db.stringValue() : null, seq.longValue(), flags);
  }

  /** One flag as in a {@link #readSnapshot snapshot}, read as tolerantly. */
  public static SdkFlag readSdkFlag(String json) {
    JsonNode node = parse(json);
    return sdkFlag(keyOf(node), node);
  }

  /** The key of a flag that was archived: {@code {key}}. */
  public static String readDeletedKey(String json) {
    return keyOf(parse(json));
  }

  private static String keyOf(JsonNode node) {
    JsonNode key = node.get("key");
    if (key == null || !key.isString()) {
      throw new InvalidJsonException(List.of(new ValidationError("key", "is required")));
    }
    return key.stringValue();
  }

  private static SdkFlag sdkFlag(String key, JsonNode node) {
    Problems problems = Problems.ignoringUnknownFields();
    ObjectReader in = ObjectReader.of(node, "", problems, Set.of());
    int version = in.requiredInt("version");
    int configVersion = in.requiredInt("configVersion");
    Flag f = flag(in);
    EnvironmentConfig config = config(in.raw("config"), "config", problems, configVersion);
    return new SdkFlag(
        new Flag(key, f.description(), f.type(), f.variations(), f.salt(), false, version),
        config,
        problems.list());
  }

  private static Flag flag(ObjectReader in) {
    return new Flag(
        in.requiredString("key"),
        in.optionalString("description"),
        in.requiredString("type"),
        in.list("variations", (n, path) -> variation(n, path, in.problems())),
        in.optionalString("salt"),
        false,
        0);
  }

  private static Variation variation(JsonNode node, String path, Problems problems) {
    ObjectReader in = ObjectReader.of(node, path, problems, Set.of("key", "value"));
    if (in == null) {
      return null;
    }
    String key = in.requiredString("key");
    JsonNode value = in.raw("value");
    FlagValue flagValue = null;
    if (value != null && value.isBoolean()) {
      flagValue = BoolValue.of(value.booleanValue());
    } else if (value != null && value.isString()) {
      String text = ObjectReader.string(value, in.pathOf("value"), problems);
      flagValue = new StringValue(text);
    } else {
      problems.add(
          in.pathOf("value"), "must be a boolean or a string, got " + ObjectReader.describe(value));
    }
    return new Variation(key, flagValue);
  }

  private static EnvironmentConfig config(
      JsonNode node, String path, Problems problems, int version) {
    ObjectReader in = ObjectReader.of(node, path, problems, CONFIG_FIELDS);
    if (in == null) {
      return null;
    }
    return new EnvironmentConfig(
        in.requiredBoolean("enabled"),
        in.requiredString("offVariation"),
        in.map("targets", (n, p) -> strings(n, p, problems)),
        in.list("rules", (n, p) -> rule(n, p, problems)),
        serve(in, "fallthrough"),
        version);
  }

  private static Rule rule(JsonNode node, String path, Problems problems) {
    ObjectReader in =
        ObjectReader.of(node, path, problems, Set.of("id", "description", "conditions", "serve"));
    if (in == null) {
      return null;
    }
    return new Rule(
        in.requiredString("id"),
        in.optionalString("description"),
        in.list("conditions", (n, p) -> condition(n, p, problems)),
        serve(in, "serve"));
  }

  private static Condition condition(JsonNode node, String path, Problems problems) {
    ObjectReader in =
        ObjectReader.of(node, path, problems, Set.of("attribute", "operator", "values", "negate"));
    if (in == null) {
      return null;
    }
    return new Condition(
        in.requiredString("attribute"),
        in.requiredString("operator"),
        in.list("values", (n, p) -> ObjectReader.string(n, p, problems)),
        in.optionalBoolean("negate", false));
  }

  private static Serve serve(ObjectReader parent, String field) {
    Problems problems = parent.problems();
    if (!parent.has(field)) {
      problems.add(parent.pathOf(field), "is required");
      return null;
    }
    ObjectReader in =
        ObjectReader.of(
            parent.raw(field),
            parent.pathOf(field),
            problems,
            Set.of("variation", "rollout", "bucketBy"));
    if (in == null) {
      return null;
    }
    if (in.has("variation") == in.has("rollout")) {
      problems.add(parent.pathOf(field), "needs either \"variation\" or \"rollout\"");
      return null;
    }
    if (in.has("variation")) {
      if (in.has("bucketBy")) {
        problems.add(in.pathOf("bucketBy"), "only applies to a rollout");
      }
      return new ServeVariation(in.optionalString("variation"));
    }
    return new ServeRollout(
        in.list("rollout", (n, p) -> weighted(n, p, problems)), in.optionalString("bucketBy"));
  }

  private static WeightedVariation weighted(JsonNode node, String path, Problems problems) {
    ObjectReader in = ObjectReader.of(node, path, problems, Set.of("variation", "weight"));
    return in == null
        ? null
        : new WeightedVariation(in.requiredString("variation"), in.requiredInt("weight"));
  }

  private static List<String> strings(JsonNode node, String path, Problems problems) {
    return ObjectReader.elements(
        node, path, problems, (n, p) -> ObjectReader.string(n, p, problems));
  }

  private static AttributeValue attribute(JsonNode node, String path, Problems problems) {
    if (node.isString()) {
      return new StringAttr(ObjectReader.string(node, path, problems));
    }
    if (node.isBoolean()) {
      return new BoolAttr(node.booleanValue());
    }
    if (node.isNumber() && Double.isFinite(node.doubleValue())) {
      return new NumberAttr(node.doubleValue());
    }
    if (node.isObject()) {
      ObjectReader in = ObjectReader.of(node, path, problems, Set.of("lat", "lon"));
      JsonNode lat = in.raw("lat");
      JsonNode lon = in.raw("lon");
      if (lat != null && lat.isNumber() && lon != null && lon.isNumber()) {
        try {
          return new LocationAttr(lat.doubleValue(), lon.doubleValue());
        } catch (IllegalArgumentException e) {
          problems.add(path, e.getMessage());
          return null;
        }
      }
    }
    problems.add(
        path,
        "must be a string, number, boolean or {lat, lon}, got " + ObjectReader.describe(node));
    return null;
  }

  // ------------------------------------------------------------------ writing

  /** The document for a seed file or an export; readable by {@link #readDocument}. */
  public static ObjectNode write(FlagDocument document) {
    ObjectNode out = flagFields(document.flag());
    ObjectNode environments = out.putObject("environments");
    document.environments().forEach((env, config) -> environments.set(env, write(config)));
    return out;
  }

  /**
   * One flag as SDKs receive it: only what evaluation needs, with this environment's configuration
   * and both versions.
   */
  public static ObjectNode writeForSdk(Flag flag, EnvironmentConfig config) {
    ObjectNode out = NODES.objectNode();
    out.put("key", flag.key());
    out.put("type", flag.type());
    out.set("variations", writeVariations(flag.variations()));
    out.put("salt", flag.salt());
    out.put("version", flag.version());
    out.put("configVersion", config.version());
    out.set("config", write(config));
    return out;
  }

  /** The flag's own fields, without versions or environments. */
  public static ObjectNode flagFields(Flag flag) {
    ObjectNode out = NODES.objectNode();
    out.put("key", flag.key());
    if (flag.description() != null) {
      out.put("description", flag.description());
    }
    out.put("type", flag.type());
    out.set("variations", writeVariations(flag.variations()));
    out.put("salt", flag.salt());
    return out;
  }

  public static ArrayNode writeVariations(List<Variation> variations) {
    ArrayNode out = NODES.arrayNode();
    for (Variation v : variations) {
      out.addObject().put("key", v.key()).set("value", write(v.value()));
    }
    return out;
  }

  /** A flag's value as a plain JSON boolean or string (or null). */
  public static JsonNode write(FlagValue value) {
    return switch (value) {
      case null -> NODES.nullNode();
      case BoolValue(boolean b) -> NODES.booleanNode(b);
      case StringValue(String s) -> NODES.stringNode(s);
    };
  }

  /** A configuration without its version; readable by {@link #readConfig}. */
  public static ObjectNode write(EnvironmentConfig config) {
    ObjectNode out = NODES.objectNode();
    out.put("enabled", config.enabled());
    out.put("offVariation", config.offVariation());
    ObjectNode targets = out.putObject("targets");
    config.targets().forEach((variation, users) -> targets.set(variation, strings(users)));
    ArrayNode rules = out.putArray("rules");
    for (Rule rule : config.rules()) {
      ObjectNode r = rules.addObject();
      r.put("id", rule.id());
      if (rule.description() != null) {
        r.put("description", rule.description());
      }
      ArrayNode conditions = r.putArray("conditions");
      for (Condition c : rule.conditions()) {
        ObjectNode n = conditions.addObject();
        n.put("attribute", c.attribute());
        n.put("operator", c.operator());
        n.set("values", strings(c.values()));
        if (c.negate()) {
          n.put("negate", true);
        }
      }
      r.set("serve", write(rule.serve()));
    }
    out.set("fallthrough", write(config.fallthrough()));
    return out;
  }

  private static ObjectNode write(Serve serve) {
    ObjectNode out = NODES.objectNode();
    switch (serve) {
      case ServeVariation(String variation) -> out.put("variation", variation);
      case ServeRollout(List<WeightedVariation> rollout, String bucketBy) -> {
        ArrayNode weights = out.putArray("rollout");
        for (WeightedVariation w : rollout) {
          weights.addObject().put("variation", w.variation()).put("weight", w.weight());
        }
        if (bucketBy != null) {
          out.put("bucketBy", bucketBy);
        }
      }
    }
    return out;
  }

  private static ArrayNode strings(List<String> values) {
    ArrayNode out = NODES.arrayNode();
    values.forEach(out::add);
    return out;
  }
}
