#!/usr/bin/env bash
# Seed demo data + users so the end-to-end journey works in the UI:
#   - 3 users: shelter / lead / volunteer (group + tenant claims; shelter bound to SH1)
#   - shelter registry (SH1) in the needs table   -> lets SHELTER post/list needs
#   - collection point (POINT1) in the inventory table -> lets LEAD create bundles
#   - volunteer VOL# record in the runs table      -> lets VOLUNTEER claim
# Registries are normally projected from Org events; we seed them directly for the demo.
# Run AFTER a successful deploy, from the repo root ($REPO). Idempotent-ish (re-creating a
# user errors harmlessly; everything else is upsert).
set -euo pipefail

export AWS_REGION="${AWS_REGION:-ap-south-1}"
ORG="${ORG:-ORG1}"; CITY="${CITY:-DEL}"; SHELTER="${SHELTER:-SH1}"; POINT="${POINT:-POINT1}"
# No hardcoded credential: use an explicit PASS from the environment, else generate a random one
# that satisfies the pool policy (upper/lower/number/symbol, >=8) and print it to the operator only.
PASS="${PASS:-$(printf 'Aa1#%s' "$(openssl rand -base64 15 | tr -dc 'A-Za-z0-9')")}"

OUT="amplify_outputs.json"
[ -f "$OUT" ] || { echo "No $OUT here — run from the repo root after deploying."; exit 1; }
rd() { node -e "console.log(require('./$OUT').$1)"; }
POOL="$(rd 'auth.user_pool_id')"
ADMIN_POOL="$(rd 'custom.adminUserPoolId')"
NEEDS_TABLE="$(rd 'custom.needsTable')"
INV_TABLE="$(rd 'custom.inventoryTable')"
RUNS_TABLE="$(rd 'custom.runsTable')"
echo "pool=$POOL admin_pool=$ADMIN_POOL needs=$NEEDS_TABLE inv=$INV_TABLE runs=$RUNS_TABLE"

# ---- users ----
# Admins live in the SEPARATE admin pool (MFA REQUIRED); all other roles in the main pool. First arg
# is the pool so the same helper seeds either. In the admin pool the demo password is still set, but
# Cognito forces TOTP setup at first sign-in (MFA REQUIRED) - that is the point.
mk_user() { # pool email group [shelterId]
  local pool="$1" email="$2" group="$3" shelter="${4:-}"
  aws cognito-idp admin-create-user --user-pool-id "$pool" --username "$email" \
    --message-action SUPPRESS \
    --user-attributes Name=email,Value="$email" Name=email_verified,Value=true \
    --region "$AWS_REGION" >/dev/null 2>&1 || echo "  ($email already exists)"
  aws cognito-idp admin-set-user-password --user-pool-id "$pool" --username "$email" \
    --password "$PASS" --permanent --region "$AWS_REGION"
  aws cognito-idp admin-add-user-to-group --user-pool-id "$pool" --username "$email" \
    --group-name "$group" --region "$AWS_REGION"
  local attrs="Name=custom:orgId,Value=$ORG Name=custom:cityId,Value=$CITY Name=custom:status,Value=APPROVED"
  [ -n "$shelter" ] && attrs="$attrs Name=custom:shelterId,Value=$shelter"
  aws cognito-idp admin-update-user-attributes --user-pool-id "$pool" --username "$email" \
    --region "$AWS_REGION" --user-attributes $attrs
  echo "  user ready: $email ($group)"
}

mk_user "$ADMIN_POOL" "admin-test@example.com"     ADMIN
mk_user "$POOL"       "shelter-test@example.com"   SHELTER "$SHELTER"
mk_user "$POOL"       "lead-test@example.com"      LEAD
mk_user "$POOL"       "volunteer-test@example.com" VOLUNTEER

# ---- registries ----
aws dynamodb put-item --table-name "$NEEDS_TABLE" --region "$AWS_REGION" --item \
  "{\"PK\":{\"S\":\"SHELTER#$SHELTER\"},\"SK\":{\"S\":\"META\"},\"orgId\":{\"S\":\"$ORG\"},\"name\":{\"S\":\"Demo Shelter\"},\"cityId\":{\"S\":\"$CITY\"}}"
echo "  shelter registry: $SHELTER -> $ORG"

aws dynamodb put-item --table-name "$INV_TABLE" --region "$AWS_REGION" --item \
  "{\"PK\":{\"S\":\"POINT#$POINT\"},\"SK\":{\"S\":\"META\"},\"orgId\":{\"S\":\"$ORG\"},\"name\":{\"S\":\"Demo Collection Point\"},\"pointCode\":{\"S\":\"P1\"}}"
echo "  collection point: $POINT -> $ORG (code P1)"

# volunteer VOL# record keyed by the volunteer's Cognito sub
VOL_SUB="$(aws cognito-idp admin-get-user --user-pool-id "$POOL" --username volunteer-test@example.com \
  --region "$AWS_REGION" --query "UserAttributes[?Name=='sub'].Value" --output text)"
aws dynamodb put-item --table-name "$RUNS_TABLE" --region "$AWS_REGION" --item \
  "{\"PK\":{\"S\":\"VOL#$VOL_SUB\"},\"SK\":{\"S\":\"META\"},\"orgId\":{\"S\":\"$ORG\"},\"activeClaims\":{\"N\":\"0\"},\"maxClaims\":{\"N\":\"3\"}}"
echo "  volunteer VOL# record: $VOL_SUB (org $ORG, maxClaims 3)"

echo
echo "Demo logins (password: $PASS):"
echo "  ADMIN      admin-test@example.com     (ADMIN pool, MFA REQUIRED - use 'Admin sign-in')"
echo "  SHELTER    shelter-test@example.com   (bound to $SHELTER)"
echo "  LEAD       lead-test@example.com"
echo "  VOLUNTEER  volunteer-test@example.com"
echo
echo "Admin console: on the login screen click 'Admin sign-in', enter admin-test@example.com + the"
echo "  password above. Because the admin pool is MFA REQUIRED, the first sign-in walks through TOTP"
echo "  setup (scan the secret in an authenticator app, enter the 6-digit code); later sign-ins ask"
echo "  only for the code. Then provision more shelters, points, and people (each new person gets a"
echo "  one-time temporary password, changed at first login; new admins land in the admin pool)."
echo
echo "Journey: SHELTER posts a need (copy its needId) -> LEAD creates a bundle at $POINT"
echo "  -> wait a few seconds for projections -> VOLUNTEER sees the bundle on the board,"
echo "  claims it with that needId -> LEAD confirms pickup (run id) -> VOLUNTEER marks delivered."
