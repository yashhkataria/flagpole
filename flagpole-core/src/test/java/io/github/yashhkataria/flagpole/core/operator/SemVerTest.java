package io.github.yashhkataria.flagpole.core.operator;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class SemVerTest {

  @ParameterizedTest(name = "{0} {2} {1}")
  @CsvSource({
    "1.10.0, 1.9.0, >", // numeric, not string, comparison
    "1.9.0, 1.10.0, <",
    "2.0.0, 1.99.99, >",
    "1.0.0, 1.0.0, =",
    "5.12.0, 5.0.0, >",
    "1.0.0-rc.1, 1.0.0, <", // a pre-release comes before its release
    "1.0.0-alpha, 1.0.0-alpha.1, <",
    "1.0.0-alpha.1, 1.0.0-alpha.beta, <", // numeric before alphanumeric
    "1.0.0-alpha.beta, 1.0.0-beta, <",
    "1.0.0-beta, 1.0.0-beta.2, <",
    "1.0.0-beta.2, 1.0.0-beta.11, <", // numeric identifiers compare as numbers
    "1.0.0-beta.11, 1.0.0-rc.1, <",
    "1.0.0+build.1, 1.0.0+build.2, =", // build metadata is ignored
    "1.0.0-rc.1+abc, 1.0.0-rc.1, =",
    "1.0.0-RC.1, 1.0.0-rc.1, <", // ASCII: uppercase sorts first
    "999999999999.0.0, 1.0.0, >"
  })
  void comparesByPrecedence(String a, String b, String expected) {
    int c = SemVer.parse(a).compareTo(SemVer.parse(b));
    assertThat(c < 0 ? "<" : c > 0 ? ">" : "=").isEqualTo(expected);
  }

  @Test
  void semverOrgPrecedenceChain() {
    List<String> ordered =
        List.of(
            "1.0.0-alpha",
            "1.0.0-alpha.1",
            "1.0.0-alpha.beta",
            "1.0.0-beta",
            "1.0.0-beta.2",
            "1.0.0-beta.11",
            "1.0.0-rc.1",
            "1.0.0");
    for (int i = 0; i + 1 < ordered.size(); i++) {
      assertThat(SemVer.parse(ordered.get(i)).compareTo(SemVer.parse(ordered.get(i + 1))))
          .as("%s < %s", ordered.get(i), ordered.get(i + 1))
          .isNegative();
    }
  }

  @ParameterizedTest(name = "\"{0}\"")
  @NullAndEmptySource
  @ValueSource(
      strings = {
        "v1.0.0", // no leading v
        "1.0",
        "1",
        "1.0.0.0",
        "01.0.0", // leading zero
        "1.02.0",
        "1.0.0-01", // leading zero in a numeric pre-release identifier
        "1.0.0-",
        "1.0.0+",
        "1.0.0-alpha..1",
        "1.0.0-al_pha",
        "1.0.0 ",
        " 1.0.0",
        "-1.0.0",
        "1.0.0-rc.1+build..1",
        "a.b.c",
        "1.0.x",
        "99999999999999999999.0.0" // too large
      })
  void rejectsInvalidVersions(String text) {
    assertThat(SemVer.parse(text)).isNull();
  }

  @ParameterizedTest(name = "\"{0}\"")
  @ValueSource(
      strings = {"0.0.0", "1.0.0-0A.is.legal", "1.0.0-x-y-z.--", "1.0.0+21AF26D3---117B344092BD"})
  void acceptsValidEdgeCases(String text) {
    assertThat(SemVer.parse(text)).isNotNull();
  }
}
