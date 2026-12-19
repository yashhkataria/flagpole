package io.github.yashhkataria.flagpole.core.model;

/** Why an evaluation fell back to the caller's default (design section 4). */
public enum ErrorKind {
  /** A rollout's {@code bucketBy} attribute is missing from the context, or isn't a string. */
  MISSING_BUCKET_KEY,
  /** The variation's value isn't the type of the caller's default. */
  WRONG_TYPE,
  /** The flag failed validation, so it can't be evaluated safely. */
  MALFORMED_FLAG
}
