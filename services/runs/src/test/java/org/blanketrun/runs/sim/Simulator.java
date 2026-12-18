package org.blanketrun.runs.sim;

import org.blanketrun.common.LocalDynamo;
import org.blanketrun.inventory.*;
import org.blanketrun.needs.*;
import org.blanketrun.org.*;
import org.blanketrun.runs.*;

import java.util.*;

/**
 * Delhi pilot simulator (PRD 01 §20.1, impl-guide 03 §17). Drives the REAL services over embedded
 * DynamoDB Local — no AWS — and reports the North Star (Weekly Verified Warm Deliveries) and the
 * core guardrails (double-claims, wasted-trip rate, fairness). This is the portfolio demo when a
 * live pilot is not possible.
 */
public class Simulator {

  public record Config(int nights, int points, int shelters, int volunteers,
                       int bundlesPerNight, int activeVolunteers, double deliverRate, double noShowRate, long seed) {
    public static Config pilot() { return new Config(7, 10, 20, 40, 25, 12, 0.90, 0.05, 42L); }
  }

  public record Metrics(int wvwd, int totalClaims, int wastedTrips, int doubleClaims,
                        int womenFamilyRequested, int womenFamilyReceived,
                        int totalRequested, int totalReceived) {
    public double wastedTripRate() { return totalClaims == 0 ? 0 : (double) wastedTrips / totalClaims; }
    public double fairnessRatio() {
      double wf = womenFamilyRequested == 0 ? 1 : (double) womenFamilyReceived / womenFamilyRequested;
      double all = totalRequested == 0 ? 1 : (double) totalReceived / totalRequested;
      return all == 0 ? 1 : wf / all;
    }
  }

  private final LocalDynamo db;
  private final Config cfg;
  private final Random rnd;
  private final String orgT, invT, needsT, runsT;

  private final InventoryService inventory;
  private final NeedsService needs;
  private final OrgService orgs;
  private final ClaimService claims;
  private final ExpireService expire;
  private final PickupService pickupSvc;
  private final DeliveryService deliverySvc;
  private final RunsProjector projector;
  private final ReconciliationService recon;

  private final Map<String, String> shelterType = new HashMap<>();   // shelterId -> MEN/WOMEN/FAMILY
  private final Deque<String> availableBundles = new ArrayDeque<>();

  public Simulator(LocalDynamo db, Config cfg) {
    this.db = db; this.cfg = cfg; this.rnd = new Random(cfg.seed());
    long n = System.nanoTime();
    orgT = "sim_org_" + n; invT = "sim_inv_" + n; needsT = "sim_needs_" + n; runsT = "sim_runs_" + n;
    for (String t : new String[]{orgT, invT, needsT, runsT}) db.createTable(t);
    inventory = new InventoryService(db.client(), invT);
    needs = new NeedsService(db.client(), needsT);
    orgs = new OrgService(db.client(), orgT);
    claims = new ClaimService(db.client(), runsT, 60, new NoopLeaseScheduler());
    expire = new ExpireService(db.client(), runsT);
    pickupSvc = new PickupService(db.client(), runsT);
    deliverySvc = new DeliveryService(db.client(), runsT);
    projector = new RunsProjector(db.client(), runsT);
    recon = new ReconciliationService(db.client(), runsT, expire);
  }

  public Metrics run() {
    seed();
    int wvwd = 0, totalClaims = 0, wasted = 0, doubleClaims = 0;
    int wfReq = 0, wfRec = 0, totalReq = 0, totalRec = 0;

    for (int night = 0; night < cfg.nights(); night++) {
      int coldBonus = (night % 3 == 0) ? 15 : 0;                 // periodic cold wave

      // 1) fresh supply at random points
      for (int i = 0; i < cfg.bundlesPerNight(); i++) {
        var ev = inventory.createBundle(new CreateBundleCommand(
            "p" + rnd.nextInt(cfg.points()), "P" + rnd.nextInt(cfg.points()), "org1",
            List.of(new BundleLine("BLANKET", "ADULT", 10))));
        ev.forEach(projector::apply);
        availableBundles.push(ev.get(0).bundleId());
      }

      // 2) shelters post tonight's need
      var openNeeds = new ArrayList<String[]>();                 // [needId, shelterId]
      for (int s = 0; s < cfg.shelters(); s++) {
        String shelterId = "s" + s;
        int qty = 15 + coldBonus + rnd.nextInt(10);
        var ev = needs.postNeeds(new PostNeedsCommand(shelterId, "org1", "del",
            List.of(new NeedLine("BLANKET", "ADULT", qty, coldBonus > 0 ? "TONIGHT" : "48H"))));
        ev.forEach(projector::apply);
        openNeeds.add(new String[]{ev.get(0).needId(), shelterId});
        totalReq += qty;
        if (!"MEN".equals(shelterType.get(shelterId))) wfReq += qty;
      }

      // 3) active volunteers each claim one available bundle against an open need
      var claimed = new ArrayList<String[]>();                   // [runId, needId, shelterId, qty, bundleId]
      for (int v = 0; v < cfg.activeVolunteers() && !availableBundles.isEmpty() && !openNeeds.isEmpty(); v++) {
        String bundleId = availableBundles.pop();
        String[] need = openNeeds.get(rnd.nextInt(openNeeds.size()));
        try {
          var res = claims.claim(new ClaimCommand(bundleId, need[0], "u" + v, "org1", 0));
          totalClaims++;
          claimed.add(new String[]{res.runId(), need[0], need[1], "10", bundleId, "u" + v});
        } catch (org.blanketrun.common.ApiError e) {
          availableBundles.push(bundleId);                       // need filled/conflict -> bundle stays available
        }
      }

      // 4) outcomes: deliver / no-show / release
      for (var c : claimed) {
        double roll = rnd.nextDouble();
        if (roll < cfg.deliverRate()) {
          int qty = Integer.parseInt(c[3]);
          // full lifecycle: lead confirms pickup -> volunteer delivers -> shelter confirms receipt
          pickupSvc.pickup("lead1", "org1", true, c[0]);   // lead confirms handover
          deliverySvc.deliver(c[5], c[0]);               // volunteer delivers (frees the volunteer)
          var rec = needs.confirmReceipt(c[2], c[1], qty);
          rec.forEach(projector::apply);
          wvwd += qty; totalRec += qty;
          if (!"MEN".equals(shelterType.get(c[2]))) wfRec += qty;
        } else {
          boolean noShow = roll < cfg.deliverRate() + cfg.noShowRate();
          if (expire.expire(c[0])) {                             // release the claim back
            availableBundles.push(c[4]);
            if (noShow) wasted++;
          }
        }
      }

      // 5) nightly integrity audit (guardrail G1): there must be no double-claimed bundle
      var report = recon.reconcile(java.time.Instant.now());
      doubleClaims += report.integrityViolations().size();
    }

    return new Metrics(wvwd, totalClaims, wasted, doubleClaims, wfReq, wfRec, totalReq, totalRec);
  }

  private void seed() {
    for (int v = 0; v < cfg.volunteers(); v++)
      orgs.approveUser(new ApproveUserCommand("u" + v, "org1", "VOLUNTEER", 2)).forEach(projector::apply);
    for (int p = 0; p < cfg.points(); p++)
      orgs.registerPoint(new RegisterPointCommand("p" + p, "org1", "Point " + p, "P" + p));
    for (int s = 0; s < cfg.shelters(); s++) {
      String type = s < 4 ? "WOMEN" : s < 8 ? "FAMILY" : "MEN";
      shelterType.put("s" + s, type);
      orgs.registerShelter(new RegisterShelterCommand("s" + s, "org1", "Shelter " + s, type));
    }
  }
}
