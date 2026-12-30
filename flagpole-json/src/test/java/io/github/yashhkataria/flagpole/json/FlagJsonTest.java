package io.github.yashhkataria.flagpole.json;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import io.github.yashhkataria.flagpole.core.model.AttributeValue.LocationAttr;
import io.github.yashhkataria.flagpole.core.model.AttributeValue.NumberAttr;
import io.github.yashhkataria.flagpole.core.model.EvalContext;
import io.github.yashhkataria.flagpole.core.model.Flag;
import io.github.yashhkataria.flagpole.core.model.FlagValue.BoolValue;
import io.github.yashhkataria.flagpole.core.model.Serve.ServeRollout;
import io.github.yashhkataria.flagpole.core.model.Variation;
import io.github.yashhkataria.flagpole.core.validate.Validator;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class FlagJsonTest {

  private static final String CONFIG =
      """
      {"enabled": true, "offVariation": "off",
       "targets": {"on": ["yash"]},
       "rules": [{"id": "beta", "conditions": [
           {"attribute": "platform", "operator": "in", "values": ["android"], "negate": true}],
         "serve": {"rollout": [{"variation": "on", "weight": 20000},
                               {"variation": "off", "weight": 80000}], "bucketBy": "city"}}],
       "fallthrough": {"variation": "off"}}
      """;

  @Test
  void seedFileReadsAndSurvivesARoundTrip() throws IOException {
    byte[] seed =
        Files.readAllBytes(Path.of(System.getProperty("flagpole.flags"), "calc-multiply.json"));
    FlagDocument document = FlagJson.readDocument(FlagJson.parse(seed));

    assertThat(document.flag().key()).isEqualTo("calc-multiply");
    assertThat(document.flag().salt()).isNull();
    assertThat(document.environments()).containsOnlyKeys("dev");
    assertThat(Validator.validate(document.flag(), document.environments().get("dev"))).isEmpty();
    assertThat(FlagJson.readDocument(FlagJson.write(document))).isEqualTo(document);
  }

  @Test
  void configKeepsEveryFieldThroughARoundTrip() {
    var config = FlagJson.readConfig(FlagJson.parse(CONFIG), 7);
    assertThat(config.version()).isEqualTo(7);
    assertThat(config.rules().getFirst().conditions().getFirst().negate()).isTrue();
    assertThat(config.rules().getFirst().serve())
        .isInstanceOfSatisfying(
            ServeRollout.class, r -> assertThat(r.bucketBy()).isEqualTo("city"));
    assertThat(FlagJson.readConfig(FlagJson.write(config), 7)).isEqualTo(config);
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      quoteCharacter = '`',
      textBlock =
          """
      "enabled": true                | "enabld": true                | enabld: unknown field
      "enabled": true                | "enabled": "yes"              | enabled: must be true or false, got a string
      "offVariation": "off"          | "offVariation": 3             | offVariation: must be a string, got 3
      "values": ["android"]          | "values": [10]                | rules[0].conditions[0].values[0]: must be a string, got 10
      "weight": 20000                | "weight": 20.5                | rules[0].serve.rollout[0].weight: must be a whole number, got 20.5
      "weight": 20000                | "weight": 99999999999         | rules[0].serve.rollout[0].weight: must be a whole number, got 99999999999
      "fallthrough": {"variation": "off"} | "fallthrough": {}        | fallthrough: needs either "variation" or "rollout"
      "targets": {"on": ["yash"]}    | "targets": {"on": "yash"}     | targets.on: must be a list, got a string
      ["yash"]                       | ["a\\u0000b"]                 | targets.on[0]: contains a character that isn't valid text
      ["yash"]                       | ["\\ud800"]                   | targets.on[0]: contains a character that isn't valid text
      """)
  void shapeErrorsCarryTheirPath(String find, String replacement, String expected) {
    String json = CONFIG.replace(find, replacement);
    assertThat(json).isNotEqualTo(CONFIG);
    var e =
        catchThrowableOfType(
            InvalidJsonException.class, () -> FlagJson.readConfig(FlagJson.parse(json), 1));
    assertThat(e.errors()).extracting(Object::toString).contains(expected);
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "{", "{\"a\": 1, \"a\": 2}", "{} {}", "nope"})
  void textThatIsNotOneJsonValueIsRefused(String text) {
    assertThatThrownBy(() -> FlagJson.parse(text)).isInstanceOf(InvalidJsonException.class);
  }

  @Test
  void contextReadsEveryAttributeType() {
    EvalContext context =
        FlagJson.readContext(
            FlagJson.parse(
                """
                {"userId": "u1", "attributes": {"age": 17, "country": "in",
                 "location": {"lat": 28.45, "lon": 77.02}}}
                """),
            "context");
    assertThat(context.attribute("age")).isEqualTo(new NumberAttr(17));
    assertThat(context.attribute("location")).isEqualTo(new LocationAttr(28.45, 77.02));
    assertThatThrownBy(
            () ->
                FlagJson.readContext(
                    FlagJson.parse("{\"attributes\": {\"location\": {\"lat\": 99, \"lon\": 0}}}"),
                    "context"))
        .hasMessageContaining("context.attributes.location: not a valid location");
  }

  @Test
  void snapshotsReadBackWhatTheServerWrites() {
    var config = FlagJson.readConfig(FlagJson.parse(CONFIG), 7);
    Flag flag =
        new Flag(
            "beta",
            null,
            "boolean",
            List.of(new Variation("off", BoolValue.FALSE), new Variation("on", BoolValue.TRUE)),
            "s",
            false,
            3);
    String json =
        "{\"db\":\"d1\",\"seq\":12,\"flags\":[" + FlagJson.writeForSdk(flag, config) + "]}";
    assertThat(FlagJson.readSnapshot(json.getBytes(StandardCharsets.UTF_8)))
        .isEqualTo(new SdkSnapshot("d1", 12, List.of(new SdkFlag(flag, config, List.of()))));
  }

  @ParameterizedTest
  @ValueSource(strings = {"[]", "{}", "{\"seq\":1}", "{\"seq\":\"1\",\"flags\":[]}", "oops"})
  void aBodyThatIsNotASnapshotIsRefused(String body) {
    assertThatThrownBy(() -> FlagJson.readSnapshot(body.getBytes(StandardCharsets.UTF_8)))
        .isInstanceOf(InvalidJsonException.class);
  }
}
