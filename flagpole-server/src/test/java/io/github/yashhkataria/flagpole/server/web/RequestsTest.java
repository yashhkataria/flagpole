package io.github.yashhkataria.flagpole.server.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class RequestsTest {

  @ParameterizedTest
  @ValueSource(strings = {"3", "\"3\"", " \"3\" "})
  void readsTheVersion(String header) {
    assertThat(Requests.ifMatch(header)).isEqualTo(3);
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", "*", "abc", "-1", "99999999999"})
  void refusesAnythingElse(String header) {
    assertThatThrownBy(() -> Requests.ifMatch(header)).isInstanceOf(ApiException.class);
  }

  @Test
  void bodyIsReadUpToTheLimit() throws IOException {
    assertThat(Requests.json(new ByteArrayInputStream("[1]".getBytes()), 3).size()).isEqualTo(1);
    assertThatThrownBy(() -> Requests.json(new ByteArrayInputStream("[12]".getBytes()), 3))
        .isInstanceOf(ApiException.class);
  }

  @Test
  void actorDefaultsToAnonymousAndIsBounded() {
    assertThat(Requests.change(null).actor()).isEqualTo("anonymous");
    assertThat(Requests.change(" yash ").actor()).isEqualTo("yash");
    assertThatThrownBy(() -> Requests.change("x".repeat(101))).isInstanceOf(ApiException.class);
  }
}
