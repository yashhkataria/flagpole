package io.github.yashhkataria.flagpole.sdk;

/** How fresh a client's flags are. Variation methods return a value in every state. */
public enum ClientState {
  /** Starting: no flags yet, and still within the startup wait. Callers get their defaults. */
  INITIALIZING,
  /** Has flags, and the last check with the server worked. */
  READY,
  /** Has flags, but the last check with the server failed. The last known flags are used. */
  STALE,
  /** No flags after the startup wait. Callers get their defaults; the client keeps trying. */
  FAILED
}
