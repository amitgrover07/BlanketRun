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

# ---- identity + region ----
aws sts get-caller-identity --query '[Account,Arn]' --output text
echo "region=$AWS_REGION"

# ---- storage layout: CloudShell $HOME is only 1 GB persistent. Amplify node_modules
#      (~1.3 GB) + the Maven repo overflow it (ENOSPC). Put heavy, regenerable dirs on
#      the larger ephemeral volume (/tmp) and symlink node_modules back into the repo. ----
BUILD_TMP="${BUILD_TMP:-/tmp/blanketrun-build}"
export NPM_CONFIG_CACHE="$BUILD_TMP/npm-cache"
MAVEN_REPO="$BUILD_TMP/m2"
mkdir -p "$NPM_CONFIG_CACHE" "$MAVEN_REPO" "$BUILD_TMP/node_modules"
# reclaim any prior partial install sitting in $HOME
[ -d node_modules ] && [ ! -L node_modules ] && rm -rf node_modules
rm -rf "$HOME/.m2/repository" 2>/dev/null || true
ln -sfn "$BUILD_TMP/node_modules" node_modules
echo "disk (home / tmp):"; df -h "$HOME" /tmp | sed 's/^/  /'

# ---- build the four Lambda fat jars (CDK references services/*/target/*-1.0.0.jar) ----
chmod +x services/mvnw 2>/dev/null || true
( cd services && MAVEN_OPTS="-Xmx512m" sh ./mvnw -q -B -DskipTests \
    -Dmaven.repo.local="$MAVEN_REPO" package )
ls -1 services/runs/target/runs-1.0.0.jar services/needs/target/needs-1.0.0.jar \
      services/inventory/target/inventory-1.0.0.jar services/org/target/org-1.0.0.jar

# ---- install infra deps + type-check ----
# Prefer `npm ci` (reproducible, verifies the committed lock's pinned versions +
# integrity hashes). The committed lock is authored on Windows and omits Linux-only
# OPTIONAL deps (e.g. the `bare` runtime's platform packages), so strict ci can fail
# on CloudShell with "Missing: ... from lock file". Fall back to `npm install`, which
# still honors the locked versions/hashes and only resolves those platform optionals.
npm ci --no-audit --no-fund || {
  echo "npm ci failed (cross-platform lock optional-dep drift); reconciling with npm install"
  npm install --no-audit --no-fund
}
npx tsc -p tsconfig.json --noEmit

# ---- deploy ALL stacks (first run also bootstraps CDK in this account/region) ----
# .amplify holds CDK synth + staged assets (hundreds of MB) — keep it off the 1 GB $HOME.
mkdir -p "$BUILD_TMP/.amplify"
[ -d .amplify ] && [ ! -L .amplify ] && rm -rf .amplify
ln -sfn "$BUILD_TMP/.amplify" .amplify
npx ampx sandbox --once

# ---- outputs ----
echo "===== amplify_outputs.json ====="
cat amplify_outputs.json
echo
echo "NEXT (one-time, not blocking):"
echo "  1. Confirm the SNS subscription email sent to $ALARM_EMAIL"
echo "  2. Bedrock console ($AWS_REGION) -> Model access -> enable Anthropic Claude Haiku"
echo "Tear down later with:  (cd ~/BlanketRun && npx ampx sandbox delete)"
