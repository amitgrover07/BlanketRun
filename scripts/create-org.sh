#!/usr/bin/env bash
# Bootstrap a NEW organisation (tenant) by creating its FIRST admin.
#
# WHY this is a script and not an in-app button:
#   "org" is a tenant. Every user, shelter, collection point and need is scoped to an orgId, and an
#   admin's orgId is pinned from their own JWT - so an in-app admin can only ever act inside their own
#   org (that is the tenant-isolation guarantee). Creating a *new* org therefore means creating the
#   first admin OF that new org, which is a platform/operator action, run here in CloudShell (already
#   authenticated and trusted) - not something a tenant admin can or should do from the UI.
#
# Once this first admin signs in (set password + set up MFA), THEY self-provision the rest of their
# org from the Admin console: shelters, collection points, and the LEAD/SHELTER/VOLUNTEER staff - all
# automatically inheriting this org's orgId.
#
# Usage (from the repo root, after a successful deploy):
#   ORG_ID=ORG_DELHI CITY=DEL ADMIN_EMAIL=admin@ngo.org bash scripts/create-org.sh
# Optional: ADMIN_PASS=... (else a random force-change password is generated and printed once).
set -euo pipefail

export AWS_REGION="${AWS_REGION:-ap-south-1}"

ORG_ID="${ORG_ID:-}"
CITY="${CITY:-DEL}"
ADMIN_EMAIL="${ADMIN_EMAIL:-}"
# Random password that satisfies the admin pool policy (upper/lower/digit/symbol, >=8). Non-permanent:
# the new admin must change it at first sign-in (on top of the pool's REQUIRED MFA). Never emailed.
ADMIN_PASS="${ADMIN_PASS:-$(printf 'Aa1#%s' "$(openssl rand -base64 15 | tr -dc 'A-Za-z0-9')")}"

if [ -z "$ORG_ID" ] || [ -z "$ADMIN_EMAIL" ]; then
  echo "Usage: ORG_ID=<new-org-id> CITY=<cityId> ADMIN_EMAIL=<first-admin-email> bash scripts/create-org.sh"
  echo "Example: ORG_ID=ORG_DELHI CITY=DEL ADMIN_EMAIL=admin@ngo.org bash scripts/create-org.sh"
  exit 1
fi

OUT="amplify_outputs.json"
[ -f "$OUT" ] || { echo "No $OUT here - run from the repo root after deploying."; exit 1; }
rd() { node -e "console.log(require('./$OUT').$1)"; }
ADMIN_POOL="$(rd 'custom.adminUserPoolId')"
echo "admin_pool=$ADMIN_POOL  region=$AWS_REGION"
echo "creating org '$ORG_ID' (city $CITY) with first admin $ADMIN_EMAIL"

# Guard: refuse if an admin with this email already exists (avoid silently re-homing them to a new org).
if aws cognito-idp admin-get-user --user-pool-id "$ADMIN_POOL" --username "$ADMIN_EMAIL" \
     --region "$AWS_REGION" >/dev/null 2>&1; then
  echo "ERROR: $ADMIN_EMAIL already exists in the admin pool. Pick a different email, or manage the"
  echo "       existing admin from the console. (Not changing an existing admin's org.)"
  exit 1
fi

# 1) create the admin (SUPPRESS: admin credentials are NEVER emailed - handed over out of band).
aws cognito-idp admin-create-user --user-pool-id "$ADMIN_POOL" --username "$ADMIN_EMAIL" \
  --message-action SUPPRESS \
  --user-attributes Name=email,Value="$ADMIN_EMAIL" Name=email_verified,Value=true \
  --region "$AWS_REGION" >/dev/null
# 2) non-permanent password -> FORCE_CHANGE_PASSWORD at first sign-in.
aws cognito-idp admin-set-user-password --user-pool-id "$ADMIN_POOL" --username "$ADMIN_EMAIL" \
  --password "$ADMIN_PASS" --region "$AWS_REGION"
# 3) ADMIN group (so the ID token carries cognito:groups=[ADMIN]).
aws cognito-idp admin-add-user-to-group --user-pool-id "$ADMIN_POOL" --username "$ADMIN_EMAIL" \
  --group-name ADMIN --region "$AWS_REGION"
# 4) tenant claims: this is what actually "creates" the org - the new admin is pinned to ORG_ID/CITY.
aws cognito-idp admin-update-user-attributes --user-pool-id "$ADMIN_POOL" --username "$ADMIN_EMAIL" \
  --region "$AWS_REGION" --user-attributes \
  Name=custom:orgId,Value="$ORG_ID" Name=custom:cityId,Value="$CITY" Name=custom:status,Value=APPROVED

echo
echo "========================================"
echo "  New org bootstrapped: $ORG_ID (city $CITY)"
echo "  First admin:          $ADMIN_EMAIL"
echo "  Temporary password:   $ADMIN_PASS"
echo "========================================"
echo "Hand this password over SECURELY (in person / trusted channel) - it is not emailed."
echo "The admin signs in via 'Admin sign-in', sets a new password, sets up an authenticator app"
echo "(MFA REQUIRED), then provisions their org's shelters, points and staff from the console."
