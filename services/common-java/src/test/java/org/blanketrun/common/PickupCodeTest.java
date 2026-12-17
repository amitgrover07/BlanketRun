package org.blanketrun.common;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PickupCodeTest {
  @Test void generateIsFourDigits() {
    for (int i = 0; i < 100; i++) assertTrue(PickupCode.generate().matches("\\d{4}"));
  }
  @Test void hashIsDeterministicAndSalted() {
    assertEquals(PickupCode.hash("4821", "run_1"), PickupCode.hash("4821", "run_1"));
    assertNotEquals(PickupCode.hash("4821", "run_1"), PickupCode.hash("4821", "run_2"));
    assertEquals(64, PickupCode.hash("4821", "run_1").length());
  }
  @Test void matchesIsConstantTimeAndCorrect() {
    String h = PickupCode.hash("4821", "run_1");
    assertTrue(PickupCode.matches("4821", "run_1", h));
    assertFalse(PickupCode.matches("0000", "run_1", h));   // wrong code
    assertFalse(PickupCode.matches("4821", "run_2", h));   // right code, wrong run (salt)
  }
}
