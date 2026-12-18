-- North Star: Weekly Verified Warm Deliveries (PRD 01 §9).
-- Items confirmed received against an OPEN need within 48h of the need being posted, per ISO week.
-- Approach: join NeedReceived events to the matching NeedPosted, keep those within 48h.
WITH posted AS (
  SELECT json_extract_scalar(data, '$.needId') AS need_id,
         from_iso8601_timestamp(occurredAt)     AS posted_at,
         orgId
  FROM blanketrun.events
  WHERE detailType = 'NeedPosted'
),
received AS (
  SELECT json_extract_scalar(data, '$.needId')        AS need_id,
         CAST(json_extract_scalar(data, '$.receivedDelta') AS integer) AS qty,
         from_iso8601_timestamp(occurredAt)           AS received_at,
         orgId
  FROM blanketrun.events
  WHERE detailType = 'NeedReceived'
),
cancelled AS (
  SELECT json_extract_scalar(data, '$.needId') AS need_id,
         from_iso8601_timestamp(occurredAt)     AS cancelled_at
  FROM blanketrun.events
  WHERE detailType = 'NeedCancelled'
)
SELECT r.orgId,
       date_trunc('week', r.received_at)              AS week,
       SUM(r.qty)                                     AS wvwd
FROM received r
JOIN posted p ON p.need_id = r.need_id
WHERE r.received_at <= p.posted_at + INTERVAL '48' HOUR
  -- "against an open need" (PRD §9.1): drop receipts that landed after the need was cancelled
  AND NOT EXISTS (
    SELECT 1 FROM cancelled c
    WHERE c.need_id = r.need_id AND c.cancelled_at <= r.received_at
  )
GROUP BY r.orgId, date_trunc('week', r.received_at)
ORDER BY week DESC;
