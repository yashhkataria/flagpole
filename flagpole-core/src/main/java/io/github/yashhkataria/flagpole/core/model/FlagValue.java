package io.github.yashhkataria.flagpole.core.model;

/** A variation's value. Boolean and string flags only (number and JSON flags are extras). */
public sealed interface FlagValue {

  /** The flag type name this value belongs to, as written in the flag document. */
  String typeName();

  /** A boolean value. */
  record BoolValue(boolean value) implements FlagValue {
    public static final BoolValue TRUE = new BoolValue(true);
    public static final BoolValue FALSE = new BoolValue(false);

    public static BoolValue of(boolean value) {
      return value ? TRUE : FALSE;
    }

    @Override
    public String typeName() {
      return Flag.TYPE_BOOLEAN;
    }
  }

  /** A string value; never null. */
  record StringValue(String value) implements FlagValue {
    public StringValue {
      if (value == null) {
        throw new IllegalArgumentException("value must not be null");
      }
    }

    @Override
    public String typeName() {
      return Flag.TYPE_STRING;
    }
  }
}
