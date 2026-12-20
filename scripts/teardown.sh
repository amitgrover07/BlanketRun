#!/usr/bin/env bash
# DELETE the entire Blanket Run sandbox - every stack (DynamoDB tables, BOTH Cognito pools, the web
# S3 bucket + CloudFront, API Gateway, EventBridge/Scheduler, SQS/SNS, CloudWatch). All sandbox
# resources use RemovalPolicy.DESTROY (and the web bucket auto-empties), so nothing is left behind.
#
# IRREVERSIBLE: this destroys all data and recreates fresh pool IDs on the next deploy.
#
# Run in AWS CloudShell (already authenticated). It re-syncs the repo to /tmp (delete needs the CDK
# app + node_modules) using the SAME build root as cloudshell-deploy.sh, so it targets the same
# sandbox that was deployed.
set -euo pipefail

export AWS_REGION="${AWS_REGION:-ap-south-1}"
BUILD_ROOT="${BUILD_ROOT:-/tmp/blanketrun}"
REPO="$BUILD_ROOT/repo"
export NPM_CONFIG_CACHE="$BUILD_ROOT/npm-cache"
mkdir -p "$BUILD_ROOT" "$NPM_CONFIG_CACHE"

# Get the code into /tmp (clone first time; else force-match origin/main).
if [ -d "$REPO/.git" ]; then
  git -C "$REPO" fetch --quiet origin main && git -C "$REPO" reset --hard origin/main
else
  git clone https://github.com/amitgrover07/BlanketRun.git "$REPO"
fi
cd "$REPO"

# delete needs the backend deps resolved (same install fallback as the deploy).
npm ci --no-audit --no-fund --no-progress || npm install --no-audit --no-fund --no-progress

echo "Deleting ALL sandbox resources in $AWS_REGION (irreversible)..."
npx ampx sandbox delete --yes

echo
echo "Teardown complete. All stacks removed."
echo "Redeploy fresh with:"
echo "  curl -fsSL https://raw.githubusercontent.com/amitgrover07/BlanketRun/main/scripts/cloudshell-deploy.sh | bash"
echo "Then reseed:  (cd $REPO && bash scripts/seed-demo.sh)"
