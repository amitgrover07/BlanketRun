package org.blanketrun.common;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;

/**
 * Pickup code = a short-lived, in-person, human-typed 4-digit OTP (PRD US-34).
 *
 * Security model (IMPORTANT):
 *  - A 4-digit code has only 10^4 entropy, so the hash is NOT the primary control.
 *    The code is protected by its PHYSICAL in-person use plus, at validation time,
 *    strict server-side rate limiting / attempt lockout and the 60-minute claim lease TTL.
 *    That validation (the pickup endpoint) lands in a later slice; it MUST enforce
 *    per-run attempt limits.
 *  - {@code hash} salts with the per-run ULID {@code runId} (80 random bits), which defeats
 *    precomputation / rainbow tables across runs.
 *  - Compare only via {@link #matches} (constant-time) to avoid timing side-channels.
 */
public final class PickupCode {
  private static final SecureRandom R = new SecureRandom();
  private PickupCode() {}

  public static String generate() { return String.format("%04d", R.nextInt(10000)); }

  /** Hex SHA-256 of runId-salted code. See class security notes — not a substitute for rate limiting. */
  public static String hash(String code, String runId) {
    byte[] d = digest(code, runId);
    var sb = new StringBuilder(64);
    for (byte b : d) sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
    return sb.toString();
  }

  /** Constant-time check of a candidate code against a stored hash (for the future pickup endpoint). */
  public static boolean matches(String candidateCode, String runId, String storedHash) {
    return MessageDigest.isEqual(
        hash(candidateCode, runId).getBytes(StandardCharsets.UTF_8),
        storedHash.getBytes(StandardCharsets.UTF_8));
  }

  private static byte[] digest(String code, String runId) {
    try {
      return MessageDigest.getInstance("SHA-256")
          .digest((runId + ":" + code).getBytes(StandardCharsets.UTF_8));
    } catch (Exception e) { throw new IllegalStateException(e); }
  }
}
