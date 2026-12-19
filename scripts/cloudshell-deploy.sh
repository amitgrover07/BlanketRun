#!/usr/bin/env bash
# Blanket Run — single self-contained CloudShell deploy.
# Clones or updates the repo, builds the Lambda jars, and deploys ALL infrastructure
# (DynamoDB x7, Cognito, API Gateway, Lambdas, EventBridge + Scheduler, SQS/SNS, CloudWatch)
# to the AWS account CloudShell is signed into. No login/keys needed — CloudShell is authenticated.
set -euo pipefail

# ---- config (edit if needed) ----
export AWS_REGION="${AWS_REGION:-ap-south-1}"
export ALARM_EMAIL="${ALARM_EMAIL:-grover.amit443@gmail.com}"
export MODEL_ID="${MODEL_ID:-in.anthropic.claude-haiku-4-5-v1:0}"

# ---- get the code (clone first time; else force-match origin/main — a deploy clone is disposable,
#      and local mode/file tweaks like chmod must not block the update) ----
cd ~
if [ -d BlanketRun/.git ]; then
  git -C BlanketRun fetch --quiet origin main && git -C BlanketRun reset --hard origin/main
else
  git clone https://github.com/amitgrover07/BlanketRun.git
fi
cd ~/BlanketRun

# ---- JDK for Maven (CloudShell has java but leaves JAVA_HOME unset) ----
if [ -z "${JAVA_HOME:-}" ] && command -v java >/dev/null; then
  export JAVA_HOME="$(dirname "$(dirname "$(readlink -f "$(command -v java)")")")"
fi
[ -x "${JAVA_HOME:-}/bin/javac" ] || { echo "No JDK (javac) at JAVA_HOME=$JAVA_HOME"; exit 1; }
echo "JAVA_HOME=$JAVA_HOME"

# ---- identity + region ----
aws sts get-caller-identity --query '[Account,Arn]' --output text
echo "region=$AWS_REGION"

# ---- build the four Lambda fat jars (CDK references services/*/target/*-1.0.0.jar) ----
chmod +x services/mvnw 2>/dev/null || true
( cd services && MAVEN_OPTS="-Xmx512m" sh ./mvnw -q -B -DskipTests package )
ls -1 services/runs/target/runs-1.0.0.jar services/needs/target/needs-1.0.0.jar \
      services/inventory/target/inventory-1.0.0.jar services/org/target/org-1.0.0.jar

# ---- install infra deps + type-check ----
npm ci
npx tsc -p tsconfig.json --noEmit

# ---- deploy ALL stacks (first run also bootstraps CDK in this account/region) ----
npx ampx sandbox --once

# ---- outputs ----
echo "===== amplify_outputs.json ====="
cat amplify_outputs.json
echo
echo "NEXT (one-time, not blocking):"
echo "  1. Confirm the SNS subscription email sent to $ALARM_EMAIL"
echo "  2. Bedrock console ($AWS_REGION) -> Model access -> enable Anthropic Claude Haiku"
echo "Tear down later with:  (cd ~/BlanketRun && npx ampx sandbox delete)"
