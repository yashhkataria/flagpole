package io.github.yashhkataria.flagpole.core.bucket;

/**
 * MurmurHash3 x86_32 (Austin Appleby's reference algorithm), implemented here so every SDK can
 * reproduce it without a library. Checked against an independent implementation by
 * testdata/bucketing-vectors.json.
 */
public final class MurmurHash3 {

  private static final int C1 = 0xcc9e2d51;
  private static final int C2 = 0x1b873593;

  private MurmurHash3() {}

  /** The 32-bit hash of {@code data} with {@code seed}, as a signed int (same bits as unsigned). */
  public static int hash32(byte[] data, int seed) {
    int h1 = seed;
    int length = data.length;
    int blocks = length / 4;

    for (int i = 0; i < blocks; i++) {
      int at = i * 4;
      int k1 =
          (data[at] & 0xff)
              | (data[at + 1] & 0xff) << 8
              | (data[at + 2] & 0xff) << 16
              | (data[at + 3] & 0xff) << 24;
      h1 ^= mixK1(k1);
      h1 = Integer.rotateLeft(h1, 13);
      h1 = h1 * 5 + 0xe6546b64;
    }

    int tail = blocks * 4;
    int remaining = length & 3;
    if (remaining > 0) {
      int k1 = 0;
      if (remaining == 3) {
        k1 ^= (data[tail + 2] & 0xff) << 16;
      }
      if (remaining >= 2) {
        k1 ^= (data[tail + 1] & 0xff) << 8;
      }
      k1 ^= data[tail] & 0xff;
      h1 ^= mixK1(k1);
    }

    h1 ^= length;
    return fmix32(h1);
  }

  /** The hash as an unsigned value in 0..2^32-1. */
  public static long hash32Unsigned(byte[] data, int seed) {
    return Integer.toUnsignedLong(hash32(data, seed));
  }

  private static int mixK1(int k1) {
    k1 *= C1;
    k1 = Integer.rotateLeft(k1, 15);
    return k1 * C2;
  }

  private static int fmix32(int h) {
    h ^= h >>> 16;
    h *= 0x85ebca6b;
    h ^= h >>> 13;
    h *= 0xc2b2ae35;
    h ^= h >>> 16;
    return h;
  }
}
