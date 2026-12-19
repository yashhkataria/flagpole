package io.github.yashhkataria.flagpole.core.bucket;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Every SDK must pass testdata/bucketing-vectors.json; these are the Java SDK's checks. */
class BucketingVectorsTest {

  private static JsonNode vectors() {
    Path file = Path.of(System.getProperty("flagpole.testdata"), "bucketing-vectors.json");
    return new ObjectMapper().readTree(file.toFile());
  }

  static Stream<Arguments> cases() {
    return vectors()
        .get("cases")
        .valueStream()
        .map(
            c ->
                Arguments.of(
                    c.get("flagKey").asString(),
                    c.get("salt").asString(),
                    c.get("bucketByValue").asString(),
                    c.get("input").asString(),
                    c.get("hash").asLong(),
                    c.get("bucket").asInt()));
  }

  static Stream<Arguments> rawHashes() {
    return vectors()
        .get("rawHashes")
        .valueStream()
        .map(c -> Arguments.of(c.get("input").asString(), c.get("hash").asLong()));
  }

  @ParameterizedTest(name = "{0} / {2} -> {5}")
  @MethodSource("cases")
  void bucketMatchesVector(
      String flagKey, String salt, String value, String input, long hash, int bucket) {
    assertThat(Bucketer.hashInput(flagKey, salt, value)).isEqualTo(input);
    assertThat(MurmurHash3.hash32Unsigned(input.getBytes(StandardCharsets.UTF_8), 0))
        .isEqualTo(hash);
    assertThat(Bucketer.bucket(flagKey, salt, value)).isEqualTo(bucket);
  }

  @ParameterizedTest(name = "\"{0}\" -> {1}")
  @MethodSource("rawHashes")
  void rawHashMatchesReference(String input, long hash) {
    assertThat(MurmurHash3.hash32Unsigned(input.getBytes(StandardCharsets.UTF_8), 0))
        .isEqualTo(hash);
  }

  @org.junit.jupiter.api.Test
  void fileHasEnoughCasesAndNonAsciiIds() {
    JsonNode cases = vectors().get("cases");
    assertThat(cases.size()).isGreaterThanOrEqualTo(50);
    assertThat(cases.valueStream().map(c -> c.get("bucketByValue").asString()))
        .anyMatch(v -> v.chars().anyMatch(ch -> ch > 127));
  }
}
