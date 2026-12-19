package org.blanketrun.runs;

import software.amazon.awssdk.services.scheduler.SchedulerClient;
import software.amazon.awssdk.services.scheduler.model.*;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

/**
 * Creates a one-time, self-deleting EventBridge schedule that fires the expire Lambda at a claim's
 * lease deadline (arch §7; ADR-012 lease model). The schedule name is keyed by runId, so an
 * at-least-once retry of the claim path creates the same schedule and the duplicate is ignored —
 * expiry stays idempotent. {@code ActionAfterCompletion.DELETE} keeps the schedule group from
 * accumulating fired one-shots.
 */
public class EventBridgeLeaseScheduler implements LeaseScheduler {
  // EventBridge Scheduler at() takes a local date-time with no zone offset; the zone is carried
  // separately by scheduleExpressionTimezone.
  private static final DateTimeFormatter AT =
      DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss").withZone(ZoneOffset.UTC);

  private final SchedulerClient client;
  private final String group;
  private final String targetArn;
  private final String roleArn;

  public EventBridgeLeaseScheduler(SchedulerClient client, String group, String targetArn, String roleArn) {
    this.client = client;
    this.group = group;
    this.targetArn = targetArn;
    this.roleArn = roleArn;
  }

  @Override
  public void scheduleExpiry(String runId, Instant at) {
    try {
      client.createSchedule(CreateScheduleRequest.builder()
          .groupName(group)
          .name("expire-" + runId)
          .scheduleExpression("at(" + AT.format(at) + ")")
          .scheduleExpressionTimezone("UTC")
          .flexibleTimeWindow(f -> f.mode(FlexibleTimeWindowMode.OFF))
          .actionAfterCompletion(ActionAfterCompletion.DELETE)
          .target(t -> t.arn(targetArn).roleArn(roleArn)
              .input("{\"runId\":\"" + runId + "\"}"))
          .build());
    } catch (ConflictException ignored) {
      // A schedule already exists for this run: the lease is already scheduled. Safe to ignore —
      // this is what makes the claim path's scheduling step idempotent under retries.
    }
  }
}
