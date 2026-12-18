-- Fairness guardrail G4 (PRD 01 §10): share of fulfilled need at women/family/children shelters
-- vs their share of open need. Target >= 0.9x. Requires shelter type joined from the Org registry
-- (ShelterRegistered events carry `type`).
WITH shelters AS (
  SELECT json_extract_scalar(data, '$.shelterId') AS shelter_id,
         json_extract_scalar(data, '$.type')      AS shelter_type
  FROM blanketrun.events
  WHERE detailType = 'ShelterRegistered'
),
posted AS (
  SELECT json_extract_scalar(data, '$.shelterId') AS shelter_id,
         CAST(json_extract_scalar(data, '$.requested') AS integer) AS requested
  FROM blanketrun.events WHERE detailType = 'NeedPosted'
),
received AS (
  SELECT json_extract_scalar(data, '$.shelterId') AS shelter_id,
         CAST(json_extract_scalar(data, '$.receivedDelta') AS integer) AS qty
  FROM blanketrun.events WHERE detailType = 'NeedReceived'
),
agg AS (
  SELECT CASE WHEN s.shelter_type IN ('WOMEN','FAMILY','CHILDREN') THEN 'underserved' ELSE 'other' END AS cohort,
         (SELECT COALESCE(SUM(requested),0) FROM posted   p WHERE p.shelter_id = s.shelter_id) AS req,
         (SELECT COALESCE(SUM(qty),0)       FROM received r WHERE r.shelter_id = s.shelter_id) AS rec
  FROM shelters s
)
SELECT
  SUM(CASE WHEN cohort='underserved' THEN rec END) * 1.0 / NULLIF(SUM(CASE WHEN cohort='underserved' THEN req END),0) AS underserved_fill,
  SUM(rec) * 1.0 / NULLIF(SUM(req),0)                                                                                 AS overall_fill
FROM agg;
-- Guardrail: underserved_fill / overall_fill should be >= 0.9
