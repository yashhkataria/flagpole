package io.github.yashhkataria.flagpole.json;

import java.util.List;

/**
 * Every active flag of one environment, as an SDK downloads it (design section 8).
 *
 * @param db which database {@code seq} counts in; null from a server that doesn't say
 * @param seq the environment's latest change number
 */
public record SdkSnapshot(String db, long seq, List<SdkFlag> flags) {

  public SdkSnapshot {
    flags = List.copyOf(flags);
  }
}
