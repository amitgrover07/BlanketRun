#!/usr/bin/env bash
# Blanket Run — one-shot infrastructure deploy (Amplify Gen 2 + CDK).
#
# This does NOT hand-create resources in the console. The infrastructure is defined as code in
# amplify/ (7 DynamoDB tables, Cognito, API Gateway, Lambdas, EventBridge + Scheduler, SQS/SNS,
# CloudWatch). This script builds the Lambda jars, then deploys the whole backend to YOUR account.
#
# Run it from the REPO ROOT in Git Bash / WSL / Linux / macOS (not from amplify/).
# Credentials are read from your environment — nothing secret is hard-coded here.
#
# Usage:
#   AWS_PROFILE=myprofile AWS_REGION=ap-south-1 ALARM_EMAIL=you@example.com bash scripts/deploy.sh
#
set -euo pipefail

# ---- config (override via env) ----
: "${AWS_REGION:=ap-south-1}"                                   # Mumbai: Delhi latency + data residency
: "${ALARM_EMAIL:=}"                                            # SNS guardrail alerts (optional but recommended)
: "${MODEL_ID:=in.anthropic.claude-haiku-4-5-v1:0}"             # Bedrock India inference profile
export AWS_REGION MODEL_ID
[ -n "$ALARM_EMAIL" ] && export ALARM_EMAIL
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

echo "==> 0. Preflight"
command -v aws  >/dev/null || { echo "AWS CLI v2 not found"; exit 1; }
command -v node >/dev/null || { echo "Node 18+ not found"; exit 1; }
java -version 2>&1 | grep -q 'version "21' || { echo "Java 21 required to build Lambda jars"; exit 1; }
# Maven needs a JDK (javac). CloudShell ships java on PATH but leaves JAVA_HOME unset — derive it.
if [ -z "${JAVA_HOME:-}" ] && command -v java >/dev/null; then
  export JAVA_HOME="$(dirname "$(dirname "$(readlink -f "$(command -v java)")")")"
fi
[ -x "${JAVA_HOME:-}/bin/javac" ] || { echo "javac not found under JAVA_HOME=$JAVA_HOME — need a JDK (not JRE)"; exit 1; }
echo "    JAVA_HOME: $JAVA_HOME"
echo "    identity:"; aws sts get-caller-identity --query '[Account,Arn]' --output text
echo "    region:   $AWS_REGION"

echo "==> 1. Check Bedrock model access (AI intake fails closed without it)"
if ! aws bedrock list-foundation-models --region "$AWS_REGION" \
      --query "modelSummaries[?contains(modelId,'claude-haiku')].modelId" --output text 2>/dev/null | grep -q haiku; then
  echo "    WARNING: Claude Haiku not visible in $AWS_REGION."
  echo "    Enable it: Bedrock console -> Model access -> enable Anthropic Claude Haiku, then re-run."
fi

echo "==> 2. Build Lambda fat jars (CDK references services/*/target/*-1.0.0.jar)"
chmod +x services/mvnw 2>/dev/null || true          # git clone can drop the exec bit
( cd services && MAVEN_OPTS="-Xmx512m" sh ./mvnw -q -B -DskipTests package )
ls -1 services/{runs,needs,inventory,org}/target/*-1.0.0.jar

echo "==> 3. Install infra dependencies (repo root)"
npm ci

echo "==> 4. Type-check the backend"
npx tsc -p tsconfig.json --noEmit

echo "==> 5. Deploy all stacks (first run also bootstraps CDK in this account/region)"
# Sandbox = isolated, ephemeral stack for YOUR account; --once deploys and exits (no watch).
# Writes amplify_outputs.json with the API URL + Cognito ids.
npx ampx sandbox --once

echo "==> 6. Done. Outputs:"
node -e "try{const o=require('./amplify_outputs.json');console.log(JSON.stringify(o.custom||o,null,2))}catch(e){console.log('see amplify_outputs.json')}"
echo
echo "Next:"
echo "  - Confirm the SNS subscription email AWS just sent to ${ALARM_EMAIL:-<set ALARM_EMAIL>}"
echo "  - Smoke test: curl the apiUrl from amplify_outputs.json (needs a Cognito JWT)"
echo "  - Tear down this sandbox when done:  npx ampx sandbox delete"
