package io.github.yashhkataria.flagpole.sdk;

/**
 * A flag is different from what this client had before. Several edits between two checks with the
 * server arrive as one change.
 *
 * @param flagVersion the flag's version now; 0 if it was removed
 * @param configVersion the version of its configuration in this environment now; 0 if removed
 */
public record FlagChange(String flagKey, Kind kind, int flagVersion, int configVersion) {

  /** What happened to the flag. */
  public enum Kind {
    CREATED,
    UPDATED,
    /** Archived: callers get their defaults from now on. */
    REMOVED
  }
}
