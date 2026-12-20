#!/usr/bin/env bash
# Blanket Run — Production AWS Deployment (out of sandbox).
#
# Why this is different from `ampx sandbox`:
#   1. Exports `CI=true`, `AWS_BRANCH=main`, and `AWS_APP_ID=<appId>` and runs `npx ampx pipeline-deploy`.
#   2. `amplify/backend.ts` evaluates `isProd = (process.env.AWS_BRANCH === 'main')`, which turns on:
#        - DynamoDB DeletionProtection = true and RemovalPolicy.RETAIN across all 8 DataStack tables
#        - Point-in-Time Recovery (PITR) on all DynamoDB tables
#        - AdminUserPool (MFA-REQUIRED) RemovalPolicy.RETAIN
#   3. Builds & tests all 4 Java 21 Lambdas (`runs`, `needs`, `inventory`, `org`) + 5 Python 3.12
#      services (`stream-publisher`, `ai-intake`, `matching`, `forecast`, `notification`),
#      publishes the SPA to S3 + CloudFront, and runs live health checks on every deployed tier.
#
# Usage in AWS CloudShell:
#   curl -fsSL https://raw.githubusercontent.com/amitgrover07/BlanketRun/main/scripts/prod-deploy.sh | bash
# Optional overrides:
#   AMPLIFY_APP_NAME=blanketrun-prod ALARM_EMAIL=ops@org.org SES_FROM_EMAIL=noreply@org.org bash scripts/prod-deploy.sh
#   RUN_TESTS=0 bash scripts/prod-deploy.sh   # skip Maven/pytest before deploy
set -euo pipefail

export AWS_REGION="${AWS_REGION:-ap-south-1}"
export ALARM_EMAIL="${ALARM_EMAIL:-grover.amit443@gmail.com}"
export MODEL_ID="${MODEL_ID:-in.anthropic.claude-haiku-4-5-20251001-v1:0}"
export AMPLIFY_APP_NAME="${AMPLIFY_APP_NAME:-blanketrun-prod}"
export AMPLIFY_BRANCH="${AMPLIFY_BRANCH:-main}"
export SES_FROM_EMAIL="${SES_FROM_EMAIL:-}"
export SES_FROM_NAME="${SES_FROM_NAME:-Blanket Run}"
export SES_REGION="${SES_REGION:-$AWS_REGION}"
RUN_TESTS="${RUN_TESTS:-1}"

# Use CloudShell's large ephemeral /tmp overlay instead of the 1 GB $HOME mount
BUILD_ROOT="${BUILD_ROOT:-/tmp/blanketrun-prod}"
REPO="$BUILD_ROOT/repo"
export NPM_CONFIG_CACHE="$BUILD_ROOT/npm-cache"
MAVEN_REPO="$BUILD_ROOT/m2"
mkdir -p "$BUILD_ROOT" "$NPM_CONFIG_CACHE" "$MAVEN_REPO"

echo "==> 1. Sync repository (main branch) into $REPO"
if [ -d "$REPO/.git" ]; then
  git -C "$REPO" fetch --quiet origin "$AMPLIFY_BRANCH" && git -C "$REPO" reset --hard "origin/$AMPLIFY_BRANCH"
else
  git clone --branch "$AMPLIFY_BRANCH" https://github.com/amitgrover07/BlanketRun.git "$REPO"
fi
cd "$REPO"

# Ensure Corretto 21 JDK (javac) is installed
find_jdk() {
  [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/javac" ] && return 0
  local jc; jc="$(command -v javac || true)"
  [ -n "$jc" ] && { export JAVA_HOME="$(dirname "$(dirname "$(readlink -f "$jc")")")"; [ -x "$JAVA_HOME/bin/javac" ] && return 0; }
  local c; c="$(ls -d /usr/lib/jvm/*/bin/javac 2>/dev/null | head -n1 || true)"
  [ -n "$c" ] && { export JAVA_HOME="$(dirname "$(dirname "$c")")"; return 0; }
  return 1
}
if ! find_jdk; then
  echo "Installing Amazon Corretto 21 JDK..."
  sudo yum -y install java-21-amazon-corretto-devel >/dev/null 2>&1 \
    || sudo dnf -y install java-21-amazon-corretto-devel >/dev/null 2>&1 || true
  find_jdk || { echo "ERROR: JDK 21 (javac) not found."; exit 1; }
fi
export PATH="$JAVA_HOME/bin:$PATH"

ACCOUNT_ID="$(aws sts get-caller-identity --query Account --output text)"
echo "Account=$ACCOUNT_ID  Region=$AWS_REGION  App=$AMPLIFY_APP_NAME  Branch=$AMPLIFY_BRANCH"

echo "==> 2. Build & test Java 21 Lambdas (runs, needs, inventory, org)"
chmod +x services/mvnw 2>/dev/null || true
if [ "$RUN_TESTS" = "1" ]; then
  ( cd services && MAVEN_OPTS="-Xmx512m" sh ./mvnw -B -Dmaven.repo.local="$MAVEN_REPO" package )
else
  ( cd services && MAVEN_OPTS="-Xmx512m" sh ./mvnw -q -B -DskipTests -Dmaven.repo.local="$MAVEN_REPO" package )
fi
ls -1 services/runs/target/runs-1.0.0.jar services/needs/target/needs-1.0.0.jar \
      services/inventory/target/inventory-1.0.0.jar services/org/target/org-1.0.0.jar

if [ "$RUN_TESTS" = "1" ] && command -v python3 >/dev/null 2>&1; then
  echo "==> 3. Run Python 3.12 microservice unit tests"
  python3 -m pip install -q pytest >/dev/null 2>&1 || true
  if python3 -m pytest --version >/dev/null 2>&1; then
    for s in ai-intake matching forecast notification stream-publisher; do
      if ls "services/$s"/test_*.py >/dev/null 2>&1 || [ -d "services/$s/tests" ]; then
        echo "  pytest services/$s"
        ( cd "services/$s" && python3 -m pytest -q )
      fi
    done
  else
    echo "  (pytest unavailable; skipping Python test run)"
  fi
fi

echo "==> 4. Install infra dependencies & type-check CDK"
npm ci --no-audit --no-fund --no-progress || npm install --no-audit --no-fund --no-progress
npx tsc -p tsconfig.json --noEmit

CDK_VERSION="2.1151.0"
echo "==> 5. Bootstrap CDK $CDK_VERSION in aws://$ACCOUNT_ID/$AWS_REGION"
npx --yes "aws-cdk@$CDK_VERSION" bootstrap "aws://$ACCOUNT_ID/$AWS_REGION"

if [ -n "$SES_FROM_EMAIL" ]; then
  echo "==> 6. Configure SES sender verification for $SES_FROM_EMAIL ($SES_REGION)"
  aws ses verify-email-identity --email-address "$SES_FROM_EMAIL" --region "$SES_REGION" || true
  SES_STATUS="$(aws ses get-identity-verification-attributes --identities "$SES_FROM_EMAIL" \
    --region "$SES_REGION" --query "VerificationAttributes.\"$SES_FROM_EMAIL\".VerificationStatus" --output text 2>/dev/null || echo Unknown)"
  echo "  SES status: $SES_STATUS"
fi

echo "==> 7. Ensure Amplify App & Production Branch exist (non-sandbox)"
APP_ID="$(aws amplify list-apps --region "$AWS_REGION" \
  --query "apps[?name=='$AMPLIFY_APP_NAME'].appId | [0]" --output text 2>/dev/null || echo None)"
if [ -z "$APP_ID" ] || [ "$APP_ID" = "None" ] || [ "$APP_ID" = "null" ]; then
  APP_ID="$(aws amplify create-app --name "$AMPLIFY_APP_NAME" --platform WEB \
    --region "$AWS_REGION" --query 'app.appId' --output text)"
  echo "  Created Amplify App: $APP_ID ($AMPLIFY_APP_NAME)"
else
  echo "  Using existing Amplify App: $APP_ID ($AMPLIFY_APP_NAME)"
fi

if ! aws amplify get-branch --app-id "$APP_ID" --branch-name "$AMPLIFY_BRANCH" \
     --region "$AWS_REGION" >/dev/null 2>&1; then
  aws amplify create-branch --app-id "$APP_ID" --branch-name "$AMPLIFY_BRANCH" \
    --stage PRODUCTION --region "$AWS_REGION" >/dev/null
  echo "  Created PRODUCTION branch: $AMPLIFY_BRANCH"
else
  aws amplify update-branch --app-id "$APP_ID" --branch-name "$AMPLIFY_BRANCH" \
    --stage PRODUCTION --region "$AWS_REGION" >/dev/null || true
  echo "  Using existing branch: $AMPLIFY_BRANCH (PRODUCTION)"
fi

# Recover automatically if a prior failed initial deploy left the branch stack in ROLLBACK_*/DELETE_FAILED/CREATE_FAILED
FAILED_STACK="$(aws cloudformation list-stacks --region "$AWS_REGION" \
  --stack-status-filter CREATE_FAILED ROLLBACK_COMPLETE ROLLBACK_FAILED DELETE_FAILED \
  --query "StackSummaries[?starts_with(StackName, 'amplify-${APP_ID}-${AMPLIFY_BRANCH}-branch-')].StackName | [0]" \
  --output text 2>/dev/null || echo None)"
if [ -n "$FAILED_STACK" ] && [ "$FAILED_STACK" != "None" ] && [ "$FAILED_STACK" != "null" ]; then
  echo "  Cleaning up previous failed stack: $FAILED_STACK"
  aws cloudformation delete-stack --stack-name "$FAILED_STACK" --region "$AWS_REGION" || true
  if ! aws cloudformation wait stack-delete-complete --stack-name "$FAILED_STACK" --region "$AWS_REGION" 2>/dev/null; then
    STUCK_RES="$(aws cloudformation list-stack-resources --stack-name "$FAILED_STACK" --region "$AWS_REGION" \
      --query "StackResourceSummaries[?ResourceStatus=='DELETE_FAILED'].LogicalResourceId" --output text 2>/dev/null || true)"
    if [ -n "$STUCK_RES" ]; then
      echo "  Retrying delete with --retain-resources on stuck failed resources: $STUCK_RES"
      aws cloudformation delete-stack --stack-name "$FAILED_STACK" --retain-resources $STUCK_RES --region "$AWS_REGION"
      aws cloudformation wait stack-delete-complete --stack-name "$FAILED_STACK" --region "$AWS_REGION"
    fi
  fi
fi

echo "==> 8. Deploy ALL production stacks via ampx pipeline-deploy (isProd=true)"
export CI=true
export AWS_APP_ID="$APP_ID"
export AWS_BRANCH="$AMPLIFY_BRANCH"
npx ampx pipeline-deploy --branch "$AWS_BRANCH" --app-id "$AWS_APP_ID"

rd() { node -e "console.log(require('./amplify_outputs.json').$1)"; }
WEB_BUCKET="$(rd 'custom.webBucket')"
WEB_DIST="$(rd 'custom.webDistributionId')"
WEB_URL="$(rd 'custom.webUrl')"
API_URL="$(rd 'custom.apiUrl')"
POOL_ID="$(rd 'auth.user_pool_id')"
CLIENT_ID="$(rd 'auth.user_pool_client_id')"
ADMIN_POOL_ID="$(rd 'custom.adminUserPoolId')"
ADMIN_CLIENT_ID="$(rd 'custom.adminUserPoolClientId')"
NEEDS_TABLE="$(rd 'custom.needsTable')"
INV_TABLE="$(rd 'custom.inventoryTable')"
RUNS_TABLE="$(rd 'custom.runsTable')"

echo "==> 9. Build & publish Web SPA to S3 + CloudFront"
( cd web && { npm ci --ignore-scripts --no-audit --no-fund --no-progress \
    || npm install --ignore-scripts --no-audit --no-fund --no-progress; } && npm run build )
cat > web/dist/config.json <<JSON
{"apiUrl":"$API_URL","userPoolId":"$POOL_ID","userPoolClientId":"$CLIENT_ID","adminUserPoolId":"$ADMIN_POOL_ID","adminUserPoolClientId":"$ADMIN_CLIENT_ID","region":"$AWS_REGION"}
JSON
aws s3 sync web/dist "s3://$WEB_BUCKET" --delete --region "$AWS_REGION"
INV_ID="$(aws cloudfront create-invalidation --distribution-id "$WEB_DIST" --paths '/*' \
  --region "$AWS_REGION" --query 'Invalidation.Id' --output text)"

echo "==> 10. Verify production services are active & protected"
for T in "$NEEDS_TABLE" "$INV_TABLE" "$RUNS_TABLE"; do
  DEL_PROT="$(aws dynamodb describe-table --table-name "$T" --region "$AWS_REGION" \
    --query 'Table.DeletionProtectionEnabled' --output text)"
  PITR="$(aws dynamodb describe-continuous-backups --table-name "$T" --region "$AWS_REGION" \
    --query 'ContinuousBackupsDescription.PointInTimeRecoveryDescription.PointInTimeRecoveryStatus' --output text)"
  echo "  DynamoDB [$T]: DeletionProtection=$DEL_PROT  PITR=$PITR"
done

WEB_CODE="$(curl -s -o /dev/null -w '%{http_code}' "$WEB_URL" || echo 000)"
API_AUTH_CODE="$(curl -s -o /dev/null -w '%{http_code}' "${API_URL%/}/needs/open" || echo 000)"
echo "  CloudFront Web UI ($WEB_URL): HTTP $WEB_CODE (expected 200)"
echo "  API Gateway Auth Guard (${API_URL%/}/needs/open unauthenticated): HTTP $API_AUTH_CODE (expected 401)"

echo
echo "========================================================================"
echo "  PRODUCTION DEPLOY COMPLETE (Non-Sandbox / AWS_BRANCH=$AMPLIFY_BRANCH)"
echo "========================================================================"
echo "  Amplify App ID:          $APP_ID ($AMPLIFY_APP_NAME)"
echo "  Web UI (CloudFront):     $WEB_URL"
echo "  REST API Gateway:        $API_URL"
echo "  Main User Pool:          $POOL_ID"
echo "  Admin MFA User Pool:     $ADMIN_POOL_ID"
echo "  CloudFront Invalidation: $INV_ID"
echo "========================================================================"
echo "NEXT ONE-TIME PRODUCTION SETUP STEPS:"
echo "  1. Create your first production organization & MFA Admin:"
echo "       cd $REPO && ORG_ID=ORG1 CITY=DEL ADMIN_EMAIL=you@org.org bash scripts/create-org.sh"
echo "     (Or seed demo org/users: cd $REPO && bash scripts/seed-demo.sh)"
echo "  2. Confirm the SNS alarm subscription email sent to: $ALARM_EMAIL"
echo "  3. Enable Anthropic Claude Haiku in AWS Bedrock ($AWS_REGION -> Model access) for AI Intake."
if [ -n "$SES_FROM_EMAIL" ]; then
echo "  4. Click the Amazon SES verification email sent to $SES_FROM_EMAIL (must show Success)."
fi
echo "  5. Once verified, you can retire any old sandbox stack with: npx ampx sandbox delete"
