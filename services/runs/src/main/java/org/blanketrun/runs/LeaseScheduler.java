package org.blanketrun.runs;
import java.time.Instant;
public interface LeaseScheduler { void scheduleExpiry(String runId, Instant at); }
