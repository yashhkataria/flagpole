package io.github.yashhkataria.flagpole.server.web;

import io.github.yashhkataria.flagpole.core.validate.Validator;
import io.github.yashhkataria.flagpole.json.FlagJson;
import io.github.yashhkataria.flagpole.server.audit.Change;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.MDC;
import tools.jackson.databind.JsonNode;

/** Reading the parts of a request the admin endpoints share. */
public final class Requests {

  public static final int MAX_BODY_BYTES = Validator.MAX_DOCUMENT_BYTES;
  public static final int MAX_IMPORT_BYTES = 16 * 1024 * 1024;
  private static final int MAX_ACTOR_LENGTH = 100;
  private static final Pattern VERSION = Pattern.compile("\"?([0-9]{1,9})\"?");

  private Requests() {}

  /** Parses a JSON body, reading at most {@code maxBytes} into memory. */
  public static JsonNode json(InputStream body, int maxBytes) throws IOException {
    byte[] bytes = body.readNBytes(maxBytes + 1);
    if (bytes.length > maxBytes) {
      throw ApiException.badRequest("the body is larger than " + maxBytes / 1024 + " KB");
    }
    return FlagJson.parse(bytes);
  }

  /** The version in an {@code If-Match} header, e.g. {@code "3"}. */
  public static int ifMatch(String header) {
    if (header == null) {
      throw ApiException.ifMatchRequired();
    }
    Matcher m = VERSION.matcher(header.trim());
    if (!m.matches()) {
      throw ApiException.badRequest("If-Match must be a version number, e.g. \"3\"");
    }
    return Integer.parseInt(m.group(1));
  }

  /** Who is making this change, for the audit log. */
  public static Change change(String actorHeader) {
    // AUTH: the actor becomes the signed-in user (Phase 5A).
    String actor =
        actorHeader == null || actorHeader.isBlank() ? "anonymous" : utf8(actorHeader).trim();
    if (actor.length() > MAX_ACTOR_LENGTH) {
      throw ApiException.badRequest("X-Actor is longer than " + MAX_ACTOR_LENGTH + " characters");
    }
    return new Change(actor, MDC.get(RequestIdFilter.MDC_KEY));
  }

  /**
   * Servers read header bytes as ISO-8859-1, but the dashboard and curl send names in UTF-8. Text
   * that isn't valid UTF-8 is kept as it was read.
   */
  private static String utf8(String header) {
    try {
      return StandardCharsets.UTF_8
          .newDecoder()
          .decode(ByteBuffer.wrap(header.getBytes(StandardCharsets.ISO_8859_1)))
          .toString();
    } catch (CharacterCodingException e) {
      return header;
    }
  }
}
