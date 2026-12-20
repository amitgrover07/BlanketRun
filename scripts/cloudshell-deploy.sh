#!/usr/bin/env bash
# Blanket Run — single self-contained CloudShell deploy.
# Builds the Lambda jars and deploys ALL infrastructure (DynamoDB, Cognito, API Gateway,
# Lambdas, EventBridge + Scheduler, SQS/SNS, CloudWatch) to the signed-in AWS account.
# No login/keys needed — CloudShell is already authenticated.
#
# IMPORTANT (CloudShell disk): $HOME is a 1 GB persistent loop mount. Amplify's
# node_modules (~1.3 GB) + the Maven repo do NOT fit there. The large ephemeral
# overlay ("/") has ~9 GB free, so this script does EVERYTHING under /tmp — it
# clones the repo there and keeps node_modules/.m2/.amplify/npm-cache on /tmp too.
# Nothing heavy is ever written to $HOME. (npm ci rebuilds node_modules as a real
# dir, so a symlink from $HOME would not survive — building in-place on /tmp is the
# only reliable fix.)
set -euo pipefail

# ---- config (edit if needed) ----
export AWS_REGION="${AWS_REGION:-ap-south-1}"
export ALARM_EMAIL="${ALARM_EMAIL:-grover.amit443@gmail.com}"
export MODEL_ID="${MODEL_ID:-in.anthropic.claude-haiku-4-5-20251001-v1:0}"

# Production email for NON-ADMIN invitations via Amazon SES (optional). Set SES_FROM_EMAIL to a verified
# sender to route the main pool's mail through SES instead of Cognito's built-in low-volume email, e.g.:
#   SES_FROM_EMAIL=noreply@yourdomain.com curl -fsSL .../cloudshell-deploy.sh | bash
# Leave it empty to keep Cognito default email. SES_REGION defaults to AWS_REGION; the sender identity
# must be verified in SES (this script requests verification), and in SES sandbox only verified
# recipients receive mail. Admin invites are never emailed, so this does not affect them.
export SES_FROM_EMAIL="${SES_FROM_EMAIL:-}"
export SES_FROM_NAME="${SES_FROM_NAME:-Blanket Run}"
export SES_REGION="${SES_REGION:-$AWS_REGION}"

# ---- build root on the big ephemeral overlay, never $HOME ----
BUILD_ROOT="${BUILD_ROOT:-/tmp/blanketrun}"
REPO="$BUILD_ROOT/repo"
export NPM_CONFIG_CACHE="$BUILD_ROOT/npm-cache"
MAVEN_REPO="$BUILD_ROOT/m2"
mkdir -p "$BUILD_ROOT" "$NPM_CONFIG_CACHE" "$MAVEN_REPO"

# ---- get the code INTO /tmp (clone first time; else force-match origin/main —
#      a deploy clone is disposable, local tweaks must not block the update) ----
if [ -d "$REPO/.git" ]; then
  git -C "$REPO" fetch --quiet origin main && git -C "$REPO" reset --hard origin/main
else
  git clone https://github.com/amitgrover07/BlanketRun.git "$REPO"
fi
cd "$REPO"

# ---- JDK for Maven (CloudShell ships a JRE: java works but javac is absent, and
#      JAVA_HOME may be unset or point at that JRE). Find a JDK; install one if none. ----
find_jdk() {
  # 1) current JAVA_HOME if it already has javac (must be non-empty: else ${JAVA_HOME:-}/bin
  #    collapses to /bin, which on AL2023 holds javac and would mask an unset JAVA_HOME)
  [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/javac" ] && return 0
  # 2) javac on PATH -> its real home
  local jc; jc="$(command -v javac || true)"
  [ -n "$jc" ] && { export JAVA_HOME="$(dirname "$(dirname "$(readlink -f "$jc")")")"; [ -x "$JAVA_HOME/bin/javac" ] && return 0; }
  # 3) any JDK under /usr/lib/jvm
  local c; c="$(ls -d /usr/lib/jvm/*/bin/javac 2>/dev/null | head -n1)"
  [ -n "$c" ] && { export JAVA_HOME="$(dirname "$(dirname "$c")")"; return 0; }
  return 1
}
if ! find_jdk; then
  echo "No JDK (javac) found — installing Corretto 21 devel..."
  sudo yum -y install java-21-amazon-corretto-devel >/dev/null 2>&1 \
    || sudo dnf -y install java-21-amazon-corretto-devel >/dev/null 2>&1 || true
  find_jdk || { echo "Still no javac. Install a JDK manually and re-run."; exit 1; }
fi
export PATH="$JAVA_HOME/bin:$PATH"
echo "JAVA_HOME=$JAVA_HOME"
javac -version

# ---- identity + region + disk ----
aws sts get-caller-identity --query '[Account,Arn]' --output text
echo "region=$AWS_REGION   build_root=$BUILD_ROOT"
echo "disk (home / overlay):"; df -h "$HOME" / | sed 's/^/  /'

# ---- build the four Lambda fat jars (CDK references services/*/target/*-1.0.0.jar) ----
chmod +x services/mvnw 2>/dev/null || true
( cd services && MAVEN_OPTS="-Xmx512m" sh ./mvnw -q -B -DskipTests \
    -Dmaven.repo.local="$MAVEN_REPO" package )
ls -1 services/runs/target/runs-1.0.0.jar services/needs/target/needs-1.0.0.jar \
      services/inventory/target/inventory-1.0.0.jar services/org/target/org-1.0.0.jar

# ---- install infra deps + type-check (node_modules lives here, on /tmp) ----
# Prefer `npm ci` (reproducible, verifies the committed lock's pinned versions +
# integrity hashes). The committed lock is authored on Windows and omits Linux-only
# OPTIONAL deps (e.g. the `bare` runtime's platform packages), so strict ci can fail
# with "Missing: ... from lock file". Fall back to `npm install`, which still honors
# the locked versions/hashes and only resolves those platform optionals.
npm ci --no-audit --no-fund --no-progress || {
  echo "npm ci failed (cross-platform lock optional-dep drift); reconciling with npm install"
  npm install --no-audit --no-fund --no-progress
}
npx tsc -p tsconfig.json --noEmit

# ---- bootstrap CDK in this account/region (one-time; idempotent — no-op if already done) ----
ACCOUNT_ID="$(aws sts get-caller-identity --query Account --output text)"
# Pin the CDK CLI to an exact version — never float to @latest/@2: this runs with the
# account's admin credentials, so an unpinned release would be a supply-chain foothold.
# NOTE: the CDK *CLI* versioning is decoupled from aws-cdk-lib (2.189.x); the CLI uses
# 2.1xxx. Any recent 2.1xxx CLI bootstraps an aws-cdk-lib 2.189 app fine.
CDK_VERSION="2.1151.0"
echo "bootstrapping CDK $CDK_VERSION: aws://$ACCOUNT_ID/$AWS_REGION"
npx --yes "aws-cdk@$CDK_VERSION" bootstrap "aws://$ACCOUNT_ID/$AWS_REGION"

# ---- SES sender verification (only when SES email is enabled) ----
# verify-email-identity is idempotent: it (re)sends the confirmation link if the address is still
# unverified and is a no-op once verified. Must happen before/independent of the pool pointing at it.
if [ -n "$SES_FROM_EMAIL" ]; then
  echo "SES: requesting verification for sender <$SES_FROM_EMAIL> in $SES_REGION (idempotent)"
  aws ses verify-email-identity --email-address "$SES_FROM_EMAIL" --region "$SES_REGION" || \
    echo "  (verify-email-identity call failed - verify the sender manually in the SES console)"
  SES_STATUS="$(aws ses get-identity-verification-attributes --identities "$SES_FROM_EMAIL" \
    --region "$SES_REGION" \
    --query "VerificationAttributes.\"$SES_FROM_EMAIL\".VerificationStatus" --output text 2>/dev/null || echo Unknown)"
  echo "  sender verification status: $SES_STATUS  (must be 'Success' before mail flows)"
fi

# ---- deploy ALL stacks ----
npx ampx sandbox --once

# ---- build + publish the web UI to S3/CloudFront ----
# Read deploy outputs (added via backend.addOutput custom) with node — no jq dependency.
rd() { node -e "console.log(require('./amplify_outputs.json').$1)"; }
WEB_BUCKET="$(rd 'custom.webBucket')"
WEB_DIST="$(rd 'custom.webDistributionId')"
WEB_URL="$(rd 'custom.webUrl')"
API_URL="$(rd 'custom.apiUrl')"
POOL_ID="$(rd 'auth.user_pool_id')"
CLIENT_ID="$(rd 'auth.user_pool_client_id')"
ADMIN_POOL_ID="$(rd 'custom.adminUserPoolId')"
ADMIN_CLIENT_ID="$(rd 'custom.adminUserPoolClientId')"

echo "building web UI..."
# Reproducible install from the committed web lock; --ignore-scripts limits install-time exec
# surface (vite/esbuild resolve via optional platform deps, no postinstall needed). Fall back to
# npm install only on the Windows->Linux optional-dep drift, same as the infra install.
( cd web && { npm ci --ignore-scripts --no-audit --no-fund --no-progress \
    || npm install --ignore-scripts --no-audit --no-fund --no-progress; } && npm run build )
# Runtime config (Cognito + API) written AFTER the build so the bundle is environment-agnostic.
cat > web/dist/config.json <<JSON
{"apiUrl":"$API_URL","userPoolId":"$POOL_ID","userPoolClientId":"$CLIENT_ID","adminUserPoolId":"$ADMIN_POOL_ID","adminUserPoolClientId":"$ADMIN_CLIENT_ID","region":"$AWS_REGION"}
JSON
aws s3 sync web/dist "s3://$WEB_BUCKET" --delete --region "$AWS_REGION"
aws cloudfront create-invalidation --distribution-id "$WEB_DIST" --paths '/*' --region "$AWS_REGION" >/dev/null
echo "web published."

# ---- outputs ----
echo "===== amplify_outputs.json ====="
cat amplify_outputs.json
echo
echo "========================================"
echo "  WEB UI:  $WEB_URL"
echo "  API:     $API_URL"
echo "========================================"
echo "NEXT (one-time, not blocking):"
echo "  1. Confirm the SNS subscription email sent to $ALARM_EMAIL"
echo "  2. Bedrock console ($AWS_REGION) -> Model access -> enable Anthropic Claude Haiku"
echo "  3. Seed demo data + users:  bash scripts/seed-demo.sh"
if [ -n "$SES_FROM_EMAIL" ]; then
echo "  4. SES: click the verification link emailed to $SES_FROM_EMAIL (status must be 'Success')."
echo "     While SES is in SANDBOX it only delivers to verified addresses - verify each test"
echo "     recipient too, or request production access: SES console ($SES_REGION) -> Account dashboard."
fi
echo "Repo + build live at: $REPO"
echo "Tear down later with:  (cd $REPO && npx ampx sandbox delete)"
