package org.blanketrun.runs;

import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.scheduler.SchedulerClient;
import software.amazon.awssdk.services.scheduler.model.*;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

class EventBridgeLeaseSchedulerTest {

  /** Minimal fake: SchedulerClient is an interface whose other methods default to throwing. */
  static class FakeScheduler implements SchedulerClient {
    CreateScheduleRequest captured;
    @Override public String serviceName() { return "scheduler"; }
    @Override public void close() {}
    @Override public CreateScheduleResponse createSchedule(CreateScheduleRequest r) {
      this.captured = r;
      return CreateScheduleResponse.builder().scheduleArn("arn:schedule").build();
    }
  }

  @Test
  void buildsOneTimeSelfDeletingScheduleTargetingExpireFn() {
    var fake = new FakeScheduler();
    var s = new EventBridgeLeaseScheduler(fake, "lease-grp", "arn:aws:lambda:fn", "arn:aws:iam:role");

    s.scheduleExpiry("01RUNX", Instant.parse("2026-01-02T03:04:05.678Z"));

    var r = fake.captured;
    assertNotNull(r, "createSchedule must be called");
    assertEquals("lease-grp", r.groupName());
    assertEquals("expire-01RUNX", r.name(), "schedule name keyed by runId -> idempotent");
    // EventBridge Scheduler at() expression: no offset, interpreted in the schedule timezone.
    assertEquals("at(2026-01-02T03:04:05)", r.scheduleExpression());
    assertEquals("UTC", r.scheduleExpressionTimezone());
    assertEquals(FlexibleTimeWindowMode.OFF, r.flexibleTimeWindow().mode());
    assertEquals(ActionAfterCompletion.DELETE, r.actionAfterCompletion(), "self-clean after firing");
    assertEquals("arn:aws:lambda:fn", r.target().arn());
    assertEquals("arn:aws:iam:role", r.target().roleArn());
    assertTrue(r.target().input().contains("01RUNX"), "payload carries runId");
  }

  @Test
  void swallowsConflictSoRetriesAreIdempotent() {
    var dup = new FakeScheduler() {
      @Override public CreateScheduleResponse createSchedule(CreateScheduleRequest r) {
        throw ConflictException.builder().message("schedule exists").build();
      }
    };
    var s = new EventBridgeLeaseScheduler(dup, "g", "arn:fn", "arn:role");
    assertDoesNotThrow(() -> s.scheduleExpiry("01RUNX", Instant.now()));
  }
}
