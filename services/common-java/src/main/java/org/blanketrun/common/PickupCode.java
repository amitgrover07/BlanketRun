package org.blanketrun.common;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
public final class PickupCode {
  private static final SecureRandom R = new SecureRandom();
  private PickupCode() {}
  public static String generate() { return String.format("%04d", R.nextInt(10000)); }
  public static String hash(String code, String runId) {
    try {
      var md = MessageDigest.getInstance("SHA-256");
      byte[] d = md.digest((runId + ":" + code).getBytes(StandardCharsets.UTF_8));
      var sb = new StringBuilder(64);
      for (byte b : d) sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
      return sb.toString();
    } catch (Exception e) { throw new IllegalStateException(e); }
  }
}
