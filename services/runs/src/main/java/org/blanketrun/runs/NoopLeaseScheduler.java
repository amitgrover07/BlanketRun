package org.blanketrun.runs;
import java.time.Instant;
public class NoopLeaseScheduler implements LeaseScheduler {
  public volatile String lastRunId;
  @Override public void scheduleExpiry(String runId, Instant at) { this.lastRunId = runId; }
}
