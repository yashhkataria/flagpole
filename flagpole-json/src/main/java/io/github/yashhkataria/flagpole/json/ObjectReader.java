package io.github.yashhkataria.flagpole.json;

import io.github.yashhkataria.flagpole.core.validate.ValidationError;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;
import tools.jackson.databind.JsonNode;

/**
 * Reads one JSON object field by field, noting problems with their paths instead of stopping at the
 * first. After a problem a getter returns a harmless stand-in; callers check {@link Problems} once
 * at the end.
 */
public final class ObjectReader {

  /** The problems found so far in one document. */
  public static final class Problems {
    private static final int MAX = 100;
    private final List<ValidationError> list = new ArrayList<>();
    private final boolean ignoreUnknownFields;

    /** For documents people write: an unknown field is probably a typo, so it's a problem. */
    public Problems() {
      this(false);
    }

    private Problems(boolean ignoreUnknownFields) {
      this.ignoreUnknownFields = ignoreUnknownFields;
    }

    /** For what SDKs download: an unknown field comes from a newer server, so it's skipped. */
    static Problems ignoringUnknownFields() {
      return new Problems(true);
    }

    List<ValidationError> list() {
      return List.copyOf(list);
    }

    public void add(String path, String message) {
      if (list.size() < MAX) {
        list.add(new ValidationError(path, message));
      }
    }

    public void throwIfAny() {
      if (!list.isEmpty()) {
        throw new InvalidJsonException(list);
      }
    }
  }

  private final JsonNode node;
  private final String path;
  private final Problems problems;

  private ObjectReader(JsonNode node, String path, Problems problems) {
    this.node = node;
    this.path = path;
    this.problems = problems;
  }

  /** Starts reading an object; null (with a problem noted) if {@code node} isn't one. */
  public static ObjectReader of(JsonNode node, String path, Problems problems, Set<String> known) {
    if (node == null || !node.isObject()) {
      problems.add(path, "must be an object, got " + describe(node));
      return null;
    }
    for (var field :
        problems.ignoreUnknownFields ? Set.<Map.Entry<String, JsonNode>>of() : node.properties()) {
      if (!known.contains(field.getKey())) {
        problems.add(join(path, field.getKey()), "unknown field");
      }
    }
    return new ObjectReader(node, path, problems);
  }

  public Problems problems() {
    return problems;
  }

  public String pathOf(String field) {
    return join(path, field);
  }

  public boolean has(String field) {
    JsonNode v = node.get(field);
    return v != null && !v.isNull();
  }

  public JsonNode raw(String field) {
    return node.get(field);
  }

  public String optionalString(String field) {
    return has(field) ? string(node.get(field), pathOf(field), problems) : null;
  }

  public String requiredString(String field) {
    if (!has(field)) {
      problems.add(pathOf(field), "is required");
      return null;
    }
    return optionalString(field);
  }

  public boolean optionalBoolean(String field, boolean fallback) {
    if (!has(field)) {
      return fallback;
    }
    if (!node.get(field).isBoolean()) {
      problems.add(pathOf(field), "must be true or false, got " + describe(node.get(field)));
      return fallback;
    }
    return node.get(field).booleanValue();
  }

  public boolean requiredBoolean(String field) {
    if (!has(field)) {
      problems.add(pathOf(field), "is required");
    }
    return optionalBoolean(field, false);
  }

  public int requiredInt(String field) {
    if (!has(field)) {
      problems.add(pathOf(field), "is required");
      return 0;
    }
    JsonNode v = node.get(field);
    if (!v.isIntegralNumber() || !v.canConvertToInt()) {
      problems.add(pathOf(field), "must be a whole number, got " + describe(v));
      return 0;
    }
    return v.intValue();
  }

  /** The field's elements, or an empty list when it's absent. */
  public <T> List<T> list(String field, BiFunction<JsonNode, String, T> element) {
    return has(field) ? elements(node.get(field), pathOf(field), problems, element) : List.of();
  }

  /** The field's entries in document order, or an empty map when it's absent. */
  public <T> Map<String, T> map(String field, BiFunction<JsonNode, String, T> value) {
    Map<String, T> out = new LinkedHashMap<>();
    if (has(field)) {
      JsonNode object = node.get(field);
      if (!object.isObject()) {
        problems.add(pathOf(field), "must be an object, got " + describe(object));
        return out;
      }
      for (var e : object.properties()) {
        String at = join(pathOf(field), e.getKey());
        checkText(e.getKey(), at, problems);
        out.put(e.getKey(), value.apply(e.getValue(), at));
      }
    }
    return out;
  }

  public static <T> List<T> elements(
      JsonNode node, String path, Problems problems, BiFunction<JsonNode, String, T> element) {
    if (!node.isArray()) {
      problems.add(path, "must be a list, got " + describe(node));
      return List.of();
    }
    List<T> out = new ArrayList<>(node.size());
    for (int i = 0; i < node.size(); i++) {
      out.add(element.apply(node.get(i), path + "[" + i + "]"));
    }
    return out;
  }

  public static String string(JsonNode node, String path, Problems problems) {
    if (!node.isString()) {
      problems.add(path, "must be a string, got " + describe(node));
      return null;
    }
    checkText(node.stringValue(), path, problems);
    return node.stringValue();
  }

  /** Postgres can't store U+0000 or half of a surrogate pair; say so instead of failing there. */
  private static void checkText(String text, String path, Problems problems) {
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      boolean pair =
          Character.isHighSurrogate(c)
              && i + 1 < text.length()
              && Character.isLowSurrogate(text.charAt(i + 1));
      if (pair) {
        i++;
      } else if (c == 0 || Character.isSurrogate(c)) {
        problems.add(path, "contains a character that isn't valid text");
        return;
      }
    }
  }

  public static String describe(JsonNode node) {
    if (node == null || node.isNull()) {
      return "null";
    }
    if (node.isString()) {
      return "a string";
    }
    if (node.isObject()) {
      return "an object";
    }
    if (node.isArray()) {
      return "a list";
    }
    return node.toString();
  }

  static String join(String path, String field) {
    return path.isEmpty() ? field : path + "." + field;
  }
}
