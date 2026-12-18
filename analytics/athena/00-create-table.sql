-- Event lake table over the EventBridge → Firehose → S3 (Parquet) sink (arch §13).
-- All blanketrun.* domain events land here, partitioned by date. Run once (or via Glue crawler).
CREATE EXTERNAL TABLE IF NOT EXISTS blanketrun.events (
  eventId        string,
  detailType     string,
  source         string,
  occurredAt     string,
  orgId          string,
  cityId         string,
  data           string            -- raw JSON payload; parse with json_extract_scalar
)
PARTITIONED BY (dt string)
STORED AS PARQUET
LOCATION 's3://REPLACE_WITH_EVENT_LAKE_BUCKET/events/'
TBLPROPERTIES ('parquet.compression' = 'SNAPPY');

-- After new partitions arrive:  MSCK REPAIR TABLE blanketrun.events;
