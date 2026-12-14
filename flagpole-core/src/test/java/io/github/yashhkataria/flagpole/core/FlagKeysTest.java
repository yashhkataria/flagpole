package io.github.yashhkataria.flagpole.core;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;

class FlagKeysTest {

  @ParameterizedTest(name = "\"{0}\" -> {1}")
  @CsvSource({
    "calc-multiply, true",
    "a1, true",
    "0-starts-with-digit, true",
    "a, false", // too short: at least 2 characters
    "-leading-dash, false",
    "Upper, false",
    "under_score, false",
    "dot.ted, false",
    "'', false",
    "a123456789012345678901234567890123456789012345678901234567890123, true", // 64 chars
    "a1234567890123456789012345678901234567890123456789012345678901234, false" // 65 chars
  })
  void validatesKeys(String key, boolean valid) {
    assertThat(FlagKeys.isValid(key)).isEqualTo(valid);
  }

  @ParameterizedTest
  @NullSource
  void nullIsInvalid(String key) {
    assertThat(FlagKeys.isValid(key)).isFalse();
  }
}
