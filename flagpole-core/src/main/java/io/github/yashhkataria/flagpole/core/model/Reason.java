package io.github.yashhkataria.flagpole.core.model;

/** Why an evaluation returned what it did (design section 4). */
public sealed interface Reason {

  Off OFF = new Off();
  TargetMatch TARGET_MATCH = new TargetMatch();
  Fallthrough FALLTHROUGH = new Fallthrough();
  FlagNotFound FLAG_NOT_FOUND = new FlagNotFound();

  /** The name used in APIs and logs, e.g. {@code RULE_MATCH}. */
  String kind();

  /** The flag is disabled in this environment: {@code offVariation} was served. */
  record Off() implements Reason {
    @Override
    public String kind() {
      return "OFF";
    }
  }

  /** The user is in one of the target lists. */
  record TargetMatch() implements Reason {
    @Override
    public String kind() {
      return "TARGET_MATCH";
    }
  }

  /** A rule matched; {@code ruleIndex} counts from 0. */
  record RuleMatch(String ruleId, int ruleIndex) implements Reason {
    @Override
    public String kind() {
      return "RULE_MATCH";
    }
  }

  /** No target or rule matched: the fallthrough was served. */
  record Fallthrough() implements Reason {
    @Override
    public String kind() {
      return "FALLTHROUGH";
    }
  }

  /** The flag doesn't exist or is archived: the caller's default was returned. */
  record FlagNotFound() implements Reason {
    @Override
    public String kind() {
      return "FLAG_NOT_FOUND";
    }
  }

  /** Something prevented a normal answer: the caller's default was returned. */
  record Error(ErrorKind errorKind) implements Reason {
    @Override
    public String kind() {
      return "ERROR";
    }
  }
}
