<#
.SYNOPSIS
  Blanket Run — Windows PowerShell in-place redeploy script.
.DESCRIPTION
  Rebuilds all Java Lambda fat JARs, typechecks and deploys Amplify/CDK stacks in-place
  (preserving DynamoDB tables and Cognito user pools), rebuilds the React SPA, syncs to S3,
  and invalidates CloudFront.
.EXAMPLE
  .\scripts\redeploy.ps1
  .\scripts\redeploy.ps1 -NoPull -Region ap-south-1
#>
param(
  [string]$Region = $(if ($env:AWS_REGION) { $env:AWS_REGION } else { "ap-south-1" }),
  [switch]$NoPull
)

$ErrorActionPreference = "Stop"
$env:AWS_REGION = $Region
if (-not $env:MODEL_ID) { $env:MODEL_ID = "in.anthropic.claude-haiku-4-5-20251001-v1:0" }

$RepoRoot = Resolve-Path (Join-Path $PSScriptRoot "..")
Push-Location $RepoRoot

try {
  if (-not $NoPull) {
    Write-Host "==> 1. Pulling latest origin/main..."
    git pull --ff-only origin main
    if ($LASTEXITCODE -ne 0) { throw "git pull failed" }
  }

  Write-Host "==> 2. Checking AWS credentials ($Region)..."
  aws sts get-caller-identity --output text
  if ($LASTEXITCODE -ne 0) { throw "AWS CLI authentication required" }

  Write-Host "==> 3. Building Java Lambda fat JARs..."
  Push-Location (Join-Path $RepoRoot "services")
  .\mvnw.cmd -q -B -DskipTests package
  $mvnExit = $LASTEXITCODE
  Pop-Location
  if ($mvnExit -ne 0) { throw "Maven package failed" }

  Write-Host "==> 4. Installing infra dependencies & deploying Amplify/CDK stacks..."
  if (-not (Test-Path (Join-Path $RepoRoot "node_modules"))) {
    npm ci --no-audit --no-fund
    if ($LASTEXITCODE -ne 0) { throw "npm ci (root) failed" }
  }
  npx tsc -p tsconfig.json --noEmit
  if ($LASTEXITCODE -ne 0) { throw "CDK TypeScript check failed" }

  npx ampx sandbox --once
  if ($LASTEXITCODE -ne 0) { throw "npx ampx sandbox --once failed" }

  $outputsPath = Join-Path $RepoRoot "amplify_outputs.json"
  if (-not (Test-Path $outputsPath)) { throw "amplify_outputs.json not found after deploy" }
  $out = Get-Content $outputsPath -Raw | ConvertFrom-Json

  $webBucket     = $out.custom.webBucket
  $webDist       = $out.custom.webDistributionId
  $webUrl        = $out.custom.webUrl
  $apiUrl        = $out.custom.apiUrl
  $poolId        = $out.auth.user_pool_id
  $clientId      = $out.auth.user_pool_client_id
  $adminPoolId   = $out.custom.adminUserPoolId
  $adminClientId = $out.custom.adminUserPoolClientId

  Write-Host "==> 5. Building web UI & syncing to S3 ($webBucket)..."
  Push-Location (Join-Path $RepoRoot "web")
  if (-not (Test-Path (Join-Path (Get-Location) "node_modules"))) {
    npm ci --ignore-scripts --no-audit --no-fund
    if ($LASTEXITCODE -ne 0) { throw "npm ci (web) failed" }
  }
  npm run build
  $webExit = $LASTEXITCODE
  Pop-Location
  if ($webExit -ne 0) { throw "web build failed" }

  $cfg = @{
    apiUrl             = $apiUrl
    userPoolId         = $poolId
    userPoolClientId   = $clientId
    adminUserPoolId    = $adminPoolId
    adminUserPoolClientId = $adminClientId
    region             = $Region
  } | ConvertTo-Json -Compress
  $cfgPath = Join-Path $RepoRoot "web\dist\config.json"
  [System.IO.File]::WriteAllText($cfgPath, $cfg, (New-Object System.Text.UTF8Encoding($false)))

  aws s3 sync (Join-Path $RepoRoot "web\dist") "s3://$webBucket" --delete --region $Region
  if ($LASTEXITCODE -ne 0) { throw "S3 sync failed" }

  $invId = aws cloudfront create-invalidation --distribution-id $webDist --paths "/*" --region $Region --query "Invalidation.Id" --output text
  if ($LASTEXITCODE -ne 0) { throw "CloudFront invalidation failed" }

  Write-Host ""
  Write-Host "========================================"
  Write-Host "  REDEPLOY COMPLETE"
  Write-Host "  WEB UI:        $webUrl"
  Write-Host "  API:           $apiUrl"
  Write-Host "  Invalidation:  $invId"
  Write-Host "========================================"
} finally {
  Pop-Location
}
