#!/usr/bin/env bash
# Blanket Run — fast in-place redeploy (CloudShell or local Linux/macOS/Git Bash).
# Updates changed Lambda JARs, API Gateway routes, SnapStart live aliases, and the S3+CloudFront
# web bundle WITHOUT wiping existing DynamoDB tables or Cognito users.
#
# Usage:
#   CloudShell (after initial deploy):
#     curl -fsSL https://raw.githubusercontent.com/amitgrover07/BlanketRun/main/scripts/redeploy.sh | bash
#   Or inside an existing checkout:
#     bash scripts/redeploy.sh
#   Skip git pull (deploy local uncommitted edits):
#     NO_PULL=1 bash scripts/redeploy.sh
set -euo pipefail

export AWS_REGION="${AWS_REGION:-ap-south-1}"
export ALARM_EMAIL="${ALARM_EMAIL:-grover.amit443@gmail.com}"
export MODEL_ID="${MODEL_ID:-in.anthropic.claude-haiku-4-5-20251001-v1:0}"
export SES_FROM_EMAIL="${SES_FROM_EMAIL:-}"
export SES_FROM_NAME="${SES_FROM_NAME:-Blanket Run}"
export SES_REGION="${SES_REGION:-$AWS_REGION}"
NO_PULL="${NO_PULL:-0}"

BUILD_ROOT="${BUILD_ROOT:-/tmp/blanketrun}"
if [ -f "amplify/backend.ts" ] && [ -f "services/pom.xml" ]; then
  REPO="$(pwd)"
  MAVEN_REPO="${MAVEN_REPO:-$HOME/.m2/repository}"
else
  REPO="$BUILD_ROOT/repo"
  export NPM_CONFIG_CACHE="${NPM_CONFIG_CACHE:-$BUILD_ROOT/npm-cache}"
  MAVEN_REPO="${MAVEN_REPO:-$BUILD_ROOT/m2}"
  mkdir -p "$BUILD_ROOT" "$NPM_CONFIG_CACHE" "$MAVEN_REPO"
  if [ -d "$REPO/.git" ]; then
    if [ "$NO_PULL" != "1" ]; then
      git -C "$REPO" fetch --quiet origin main && git -C "$REPO" reset --hard origin/main
    fi
  else
    git clone https://github.com/amitgrover07/BlanketRun.git "$REPO"
  fi
fi

cd "$REPO"
if [ "$NO_PULL" != "1" ] && [ -d ".git" ]; then
  echo "==> 1. Syncing latest main branch..."
  git pull --ff-only origin main || true
fi

find_jdk() {
  [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/javac" ] && return 0
  local jc; jc="$(command -v javac || true)"
  [ -n "$jc" ] && { export JAVA_HOME="$(dirname "$(dirname "$(readlink -f "$jc")")")"; [ -x "$JAVA_HOME/bin/javac" ] && return 0; }
  local c; c="$(ls -d /usr/lib/jvm/*/bin/javac 2>/dev/null | head -n1)"
  [ -n "$c" ] && { export JAVA_HOME="$(dirname "$(dirname "$c")")"; return 0; }
  return 1
}
if ! find_jdk; then
  echo "No JDK (javac) found — installing Corretto 21 devel..."
  sudo yum -y install java-21-amazon-corretto-devel >/dev/null 2>&1 \
    || sudo dnf -y install java-21-amazon-corretto-devel >/dev/null 2>&1 || true
  find_jdk || { echo "Still no javac. Install JDK 21 and re-run."; exit 1; }
fi
export PATH="$JAVA_HOME/bin:$PATH"

echo "==> 2. Identity & region check"
aws sts get-caller-identity --query '[Account,Arn]' --output text
echo "region=$AWS_REGION  repo=$REPO"

echo "==> 3. Build Lambda fat JARs"
chmod +x services/mvnw 2>/dev/null || true
( cd services && MAVEN_OPTS="-Xmx512m" sh ./mvnw -q -B -DskipTests -Dmaven.repo.local="$MAVEN_REPO" package )

echo "==> 4. Type-check & deploy backend stacks (in-place update)"
if [ ! -d "node_modules" ]; then
  npm ci --no-audit --no-fund --no-progress || npm install --no-audit --no-fund --no-progress
fi
npx tsc -p tsconfig.json --noEmit
npx ampx sandbox --once

rd() { node -e "console.log(require('./amplify_outputs.json').$1)"; }
WEB_BUCKET="$(rd 'custom.webBucket')"
WEB_DIST="$(rd 'custom.webDistributionId')"
WEB_URL="$(rd 'custom.webUrl')"
API_URL="$(rd 'custom.apiUrl')"
POOL_ID="$(rd 'auth.user_pool_id')"
CLIENT_ID="$(rd 'auth.user_pool_client_id')"
ADMIN_POOL_ID="$(rd 'custom.adminUserPoolId')"
ADMIN_CLIENT_ID="$(rd 'custom.adminUserPoolClientId')"

echo "==> 5. Build web UI & publish to S3/CloudFront"
( cd web && { [ -d "node_modules" ] || npm ci --ignore-scripts --no-audit --no-fund --no-progress || npm install --ignore-scripts --no-audit --no-fund --no-progress; } && npm run build )
cat > web/dist/config.json <<JSON
{"apiUrl":"$API_URL","userPoolId":"$POOL_ID","userPoolClientId":"$CLIENT_ID","adminUserPoolId":"$ADMIN_POOL_ID","adminUserPoolClientId":"$ADMIN_CLIENT_ID","region":"$AWS_REGION"}
JSON
aws s3 sync web/dist "s3://$WEB_BUCKET" --delete --region "$AWS_REGION"
INV_ID="$(aws cloudfront create-invalidation --distribution-id "$WEB_DIST" --paths '/*' --region "$AWS_REGION" --query 'Invalidation.Id' --output text)"

echo
echo "========================================"
echo "  REDEPLOY COMPLETE"
echo "  WEB UI:        $WEB_URL"
echo "  API:           $API_URL"
echo "  Invalidation:  $INV_ID"
echo "========================================"
