package org.blanketrun.runs.sim;

import org.blanketrun.common.LocalDynamo;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

class SimulatorTest {
  static LocalDynamo db;
  @BeforeAll static void up() { db = LocalDynamo.start(); }
  @AfterAll static void down() { db.stop(); }

  @Test void pilotSeasonMeetsGuardrails() {
    var m = new Simulator(db, Simulator.Config.pilot()).run();

    System.out.printf("%n=== Blanket Run — Delhi pilot simulation (7 nights) ===%n");
    System.out.printf("North Star (WVWD, items delivered vs open need): %d%n", m.wvwd());
    System.out.printf("Claims: %d | wasted trips: %d (%.1f%%)%n", m.totalClaims(), m.wastedTrips(), m.wastedTripRate() * 100);
    System.out.printf("Double-claims (guardrail G1): %d%n", m.doubleClaims());
    System.out.printf("Fairness (women/family fulfilment vs overall): %.2fx%n", m.fairnessRatio());
    System.out.printf("Received: %d / requested %d%n%n", m.totalReceived(), m.totalRequested());

    assertEquals(0, m.doubleClaims(), "G1: a bundle must never be double-claimed");
    assertTrue(m.wvwd() > 0, "the pilot should deliver warm items");
    assertTrue(m.totalClaims() > 0, "volunteers should complete claims");
    assertTrue(m.wastedTripRate() <= 0.10, "G6: wasted-trip rate should stay <= 10%");
  }
}
