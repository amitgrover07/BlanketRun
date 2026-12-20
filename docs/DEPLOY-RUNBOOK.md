# Blanket Run — Deploy Runbook

Ordered checklist to take the repo from `main` to a running AWS deployment. Assumes the code on `main`
(all tests green locally). Fuller background: `03-aws-implementation-guide.md`. Region: `ap-south-1`.

> **Status legend:** ✅ code ready on `main` · 🔧 wiring to finish before/at deploy (see "Gaps").

## 0. Prereqs (your laptop)
- [ ] Install AWS CLI v2, Node 22, Java 21 (Corretto), Python 3.12. (Maven via the committed `services/mvnw`.)
- [ ] `aws configure sso` → profile `blanketrun`, region `ap-south-1`; `aws sts get-caller-identity` works.

## 1. AWS account safety (impl-guide §1)
- [ ] New account on the Free plan; secure root with MFA; **never** create root keys.
- [ ] Budgets: $5 / $10 / $25 email alerts (guardrail G17).
- [ ] IAM Identity Center user `amit` with `AdministratorAccess`; log in via the access portal.

## 2. Bootstrap the project (impl-guide §3)
- [ ] `npm create amplify@latest` is NOT needed — this repo already has `amplify/`. Run `cd amplify && npm ci`.
- [ ] Replace the raw-CDK auth/api/stacks wiring with a `backend.ts` that assembles the stack functions already written in `amplify/stacks/*`:
      `buildAuth`, `buildApi`, `buildRunsTable`+`buildRunsService`, needs/inventory/org/forecast/intake/notification tables, `buildEventBackbone`, `buildObservability`. 🔧
- [ ] `npx ampx sandbox` → first run bootstraps CDK (accept the browser prompt). Confirms the stacks deploy.

## 3. Auth (Cognito) (impl-guide §4, ADR-009)
- [ ] Decide email-only (pilot) vs phone OTP (needs TRAI **DLT registration** — budget weeks). Email recommended for the pilot.
- [ ] Confirm the web client is write-scoped (cannot set `custom:orgId`/`status`) — already in `api-stack.ts`.
- [ ] Create the first ADMIN user; set `custom:orgId = org_pilot` via `AdminUpdateUserAttributes`
  (the demo seed does this for `ORG1`). To stand up **another** org later, bootstrap its first admin:
  `ORG_ID=ORG_X CITY=DEL ADMIN_EMAIL=admin@x.org bash scripts/create-org.sh` — that admin then
  self-provisions their org from the console (orgs are tenants; a tenant admin cannot create orgs).

### 3a. Production email via SES (non-admin invitations)
By default the main pool uses Cognito's built-in email (low volume, weak deliverability). To send
non-admin invitation emails through **Amazon SES**, set `SES_FROM_EMAIL` to a verified sender when you
run the deploy one-liner:

```bash
SES_FROM_EMAIL=noreply@yourdomain.com curl -fsSL https://raw.githubusercontent.com/amitgrover07/BlanketRun/main/scripts/cloudshell-deploy.sh | bash
```

- The deploy script calls `ses verify-email-identity` (idempotent); **click the verification link**
  SES emails to that address — status must read `Success` before mail flows.
- Optional: `SES_FROM_NAME` (default `Blanket Run`), `SES_REGION` (default = `AWS_REGION`). The sender
  identity must live in `SES_REGION`, and Cognito must support SES in that region.
- [ ] **SES sandbox:** a new SES account only delivers to **verified** recipients. For the pilot, verify
  each test recipient too; for GA, request **production access** (SES console → Account dashboard).
- Admin invitations are **never** emailed (MFA-enrollment bypass) — SES does not affect them; the admin
  temp password is handed over out of band.

## 4. Backend build + deploy (impl-guide §7–§13)
- [ ] `cd services && ./mvnw -q -B package` (builds the Java JAR incl. all handlers + runs tests).
- [ ] Package the Python Lambdas: for `ai-intake matching forecast notification stream-publisher`, `pip install -r` (none currently) + zip.
- [ ] `npx ampx pipeline-deploy --branch main --app-id <id>` (or via Amplify Hosting, §15 / `amplify.yml`).
- [ ] Verify in console: DynamoDB tables (Runs/Needs/Inventory/Org/Forecast/Notif/Idempotency) with streams + PITR; Lambdas on the `live` alias with SnapStart; API Gateway `/runs/claims` with the Cognito authorizer.

## 5. Event backbone (ADR-015)
- [ ] Deploy `events-stack.ts` (bus, DLQ encrypted, per-table stream publishers, rule → projector). 🔧 Add the `ProjectionLambda` entrypoint that wraps `ProjectionHandler` (reads the EventBridge event, calls `handle(detailType, detailJson)`).
- [ ] Smoke test: create a bundle via the API → confirm an `BundleCreated` event on the bus → ALLOC projected.

## 6. AI (Bedrock) (impl-guide §12)
- [ ] Bedrock console → request access to **Claude Haiku** (one-time use-case form, minutes).
- [ ] Find the India (`in.`) inference-profile id; put it in Parameter Store `/blanketrun/ai/modelId`.
- [ ] IntakeFn IAM already grants invoke on the profile + both regional FM ARNs.

## 7. Forecast + weather
- [ ] ForecastFn nightly schedule (15:30 UTC) already in `forecast-service.ts`. 🔧 Add the `forecast.handler` entry that pulls `weather.fetch` and writes ForecastTable.
- [ ] Open-Meteo needs no key; confirm egress works.

## 8. Analytics + dashboard (THIS is the metrics/perf dashboard)
- [ ] Deploy `observability-stack.ts` → CloudWatch dashboard **BlanketRun-Guardrails** + alarms → SNS email. Confirm the SNS subscription.
- [ ] 🔧 Emit the custom metrics the dashboard reads (Powertools EMF, namespace `BlanketRun`): `ClaimLambda` → `ClaimSucceeded`/`ClaimConflict`; reconciliation → `IntegrityViolation`; notification → `AlertLatencyMs`.
- [ ] Analytics: create the S3 event-lake bucket + a Firehose delivery stream from the bus (Parquet). Run `analytics/athena/00-create-table.sql` (set the bucket), then `wvwd.sql` / `fairness.sql` as saved queries.

## 9. Go-live checklist (impl-guide §18)
- [ ] Prod tables: PITR on, deletion protection on, RETAIN.
- [ ] CORS restricted to the prod Amplify domain (currently `*`). 🔧
- [ ] MFA enforced for ADMIN.
- [ ] Concurrency test green against prod-like data.
- [ ] Women's-shelter addresses hidden until claim (K7) — enforce in the shelter read path. 🔧
- [ ] Runbooks: claims-stuck, bedrock-down, rollback.

## Gaps to finish before a full deploy (the "mechanical bucket")
These are clones of proven patterns already on `main`:
1. **`backend.ts`** assembling all stack functions (§2).
2. **Lambda entrypoints**: `ProjectionLambda`, `forecast.handler`, and the remaining HTTP handlers (needs/inventory/org/intake/match/redirect) — each a clone of `ClaimLambda` over its service.
3. **Outbox emission** on Inventory/Org/Runs mutations + the remaining Needs mutations (Needs `postNeeds` is the worked example).
4. **Custom-metric emission** (Powertools EMF) for the dashboard widgets.
5. **Firehose → S3** delivery wiring for the event lake.
6. CORS tighten, women's-shelter address gating.

## Teardown / pause (save money)
- `npx ampx sandbox delete`; delete a branch env from the Amplify console. Off-season idle < $1/mo; disable the nightly forecast schedule.
