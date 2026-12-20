#!/usr/bin/env bash
# One-off backfill: add GSI1 open-board keys to OPEN needs that were posted BEFORE the
# GSI1-population code shipped. Such needs are visible on a shelter's own board (base table)
# but missing from GET /needs/open (the org-wide board reads GSI1), which shows up as the
# shelter dashboard counting more open needs than the lead/volunteer board.
#
# Safe to run repeatedly: it only touches OPEN NEED# items that lack GSI1PK, and derives the
# keys the same way NeedsService.postNeeds does (GSI1PK=orgId#cityId#OPEN,
# GSI1SK=urgencyRank#createdAt#needId). Run from the repo root after a deploy.
set -euo pipefail

export AWS_REGION="${AWS_REGION:-ap-south-1}"
OUT="amplify_outputs.json"
[ -f "$OUT" ] || { echo "No $OUT here - run from the repo root after deploying."; exit 1; }
NEEDS_TABLE="$(node -e "console.log(require('./$OUT').custom.needsTable)")"
echo "needs table = $NEEDS_TABLE"

rank() { case "$1" in TONIGHT) echo 1;; 48H) echo 2;; *) echo 3;; esac; }

# Scan OPEN needs that have no GSI1PK yet.
items="$(aws dynamodb scan --table-name "$NEEDS_TABLE" --region "$AWS_REGION" \
  --filter-expression 'begins_with(SK, :n) AND #s = :o AND attribute_not_exists(GSI1PK)' \
  --expression-attribute-names '{"#s":"status"}' \
  --expression-attribute-values '{":n":{"S":"NEED#"},":o":{"S":"OPEN"}}' \
  --output json | node -e '
    const d = JSON.parse(require("fs").readFileSync(0,"utf8"));
    for (const it of (d.Items||[])) {
      const g = (k)=> it[k] && it[k].S ? it[k].S : "";
      const needId = g("SK").replace(/^NEED#/,"");
      console.log([g("PK"), g("orgId"), g("cityId"), g("urgency"), g("createdAt"), needId].join("\t"));
    }')"

[ -z "$items" ] && { echo "Nothing to backfill - all OPEN needs already on the board."; exit 0; }

count=0
while IFS=$'\t' read -r pk org city urg created needId; do
  [ -z "$pk" ] && continue
  gpk="${org}#${city}#OPEN"
  gsk="$(rank "$urg")#${created}#${needId}"
  aws dynamodb update-item --table-name "$NEEDS_TABLE" --region "$AWS_REGION" \
    --key "{\"PK\":{\"S\":\"$pk\"},\"SK\":{\"S\":\"NEED#$needId\"}}" \
    --update-expression 'SET GSI1PK = :pk, GSI1SK = :sk' \
    --condition-expression 'attribute_not_exists(GSI1PK)' \
    --expression-attribute-values "{\":pk\":{\"S\":\"$gpk\"},\":sk\":{\"S\":\"$gsk\"}}" >/dev/null
  echo "  backfilled $needId -> $gpk / $gsk"
  count=$((count+1))
done <<< "$items"

echo "Done. Backfilled $count need(s). They now appear on GET /needs/open."
