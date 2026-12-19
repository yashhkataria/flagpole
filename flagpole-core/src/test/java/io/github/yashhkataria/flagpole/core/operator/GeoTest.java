package io.github.yashhkataria.flagpole.core.operator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class GeoTest {

  @ParameterizedTest(name = "{0}")
  @CsvSource(
      delimiter = '|',
      value = {
        "same point | 28.4595 | 77.0266 | 28.4595 | 77.0266 | 0.0 | 0.001",
        "one degree of longitude at the equator | 0 | 0 | 0 | 1 | 111.195 | 0.01",
        "Gurugram to New Delhi | 28.4595 | 77.0266 | 28.6139 | 77.2090 | 25.0 | 1.0",
        "across the antimeridian | 0 | 179.5 | 0 | -179.5 | 111.195 | 0.01",
        "pole to pole | 90 | 0 | -90 | 0 | 20015.09 | 0.01",
        "antipodes | 0 | 0 | 0 | 180 | 20015.09 | 0.01"
      })
  void haversineDistance(
      String name, double lat1, double lon1, double lat2, double lon2, double km, double tol) {
    assertThat(Geo.distanceKm(lat1, lon1, lat2, lon2)).isCloseTo(km, within(tol));
  }
}
