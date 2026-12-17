package org.blanketrun.common;
import java.security.SecureRandom;
public final class Ulid {
  private static final char[] E = "0123456789ABCDEFGHJKMNPQRSTVWXYZ".toCharArray();
  private static final SecureRandom R = new SecureRandom();
  private Ulid() {}
  public static String next() {
    long t = System.currentTimeMillis();
    byte[] rnd = new byte[10]; R.nextBytes(rnd);
    char[] out = new char[26];
    for (int i = 9; i >= 0; i--) { out[i] = E[(int) (t & 0x1F)]; t >>>= 5; }
    int bits = 0, buf = 0, idx = 10;
    for (byte b : rnd) {
      buf = (buf << 8) | (b & 0xFF); bits += 8;
      while (bits >= 5) { bits -= 5; out[idx++] = E[(buf >>> bits) & 0x1F]; }
    }
    if (idx < 26) out[idx] = E[(buf << (5 - bits)) & 0x1F];
    return new String(out);
  }
}
