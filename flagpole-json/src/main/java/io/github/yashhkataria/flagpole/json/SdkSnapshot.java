package io.github.yashhkataria.flagpole.json;

import java.util.List;

/**
 * Every active flag of one environment, as an SDK downloads it (design section 8).
 *
 * @param seq the environment's latest change number
 */
public record SdkSnapshot(long seq, List<SdkFlag> flags) {

  public SdkSnapshot {
    flags = List.copyOf(flags);
  }
}
