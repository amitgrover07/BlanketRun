# Blanket Run — Complete End-to-End System Documentation

> **Single-Document Reference:** Architecture, AWS Stack, Multi-Party Workflows, Codebase Inventory, Product Book Foundations, AI Tooling, and PRD-to-Code Traceability.
>
> **GitHub Source Code:** [https://github.com/amitgrover07/BlanketRun](https://github.com/amitgrover07/BlanketRun) (`main` branch, verified at commit `e3486ad` on 2026-12-20).

---

## Table of Contents

1. [Project Overview & Domain Context](#1-project-overview--domain-context)
2. [Product Strategy Foundations (The Books Applied)](#2-product-strategy-foundations-the-books-applied)
3. [AI Tools & Engineering Workflow Used to Build Blanket Run](#3-ai-tools--engineering-workflow-used-to-build-blanket-run)
4. [System & AWS Architecture Diagrams](#4-system--aws-architecture-diagrams)
5. [AWS Stack: Designed vs. Implemented in Code](#5-aws-stack-designed-vs-implemented-in-code)
6. [Complete End-to-End Flow for All Parties](#6-complete-end-to-end-flow-for-all-parties)
7. [API Gateway Routes, Lambda Handlers & DynamoDB Data Model](#7-api-gateway-routes-lambda-handlers--dynamodb-data-model)
8. [GitHub Source Code Inventory (Every Module & File)](#8-github-source-code-inventory-every-module--file)
9. [Original PRD vs. Current Implementation (`e3486ad`) Traceability Matrix](#9-original-prd-vs-current-implementation-e3486ad-traceability-matrix)
10. [Known Gaps, Discrepancies & Recommended Rectifications](#10-known-gaps-discrepancies--recommended-rectifications)

---

## 1. Project Overview & Domain Context

| Attribute | Value |
|---|---|
| **Product** | Blanket Run |
| **Owner** | Amit Grover (Product Manager + Developer) |
| **Source Repository** | [https://github.com/amitgrover07/BlanketRun](https://github.com/amitgrover07/BlanketRun) (branch `main`, commit `e3486ad`) |
| **Target City & Window** | Delhi (NCT), India — aligned to the **Delhi Winter Action Plan (15 November – 15 March)** |
| **Primary AWS Region** | `ap-south-1` (Mumbai), with India cross-region Bedrock inference (`ap-south-1` + `ap-south-2` Hyderabad) |
| **Tech Stack** | AWS Amplify Gen 2 / CDK (`TypeScript`), AWS Lambda (`Java 21` + `Python 3.12`), Amazon DynamoDB, EventBridge + Scheduler, Cognito (dual pools), API Gateway REST, S3 + CloudFront OAC, CloudWatch + SNS, React + Vite (`TypeScript`) |
| **Reference Docs** | `01-product-strategy.md` (PRD), `02-architecture.md`, `03-aws-implementation-guide.md`, `04-decision-log.md` (ADRs 001–015), `BUILD_LOG.md`, `docs/USER-GUIDE.md`, `docs/DEPLOY-RUNBOOK.md` |

### The Problem Being Solved
Every winter in Delhi, volunteer groups collect thousands of donated blankets, jackets, sweaters, and shawls at schools, RWAs, offices, and temples, then try to deliver them to night shelters and street hotspots. According to the PRD's public Delhi context:
- **DUSIB permanent night shelters:** 197 (153 men, 17 women, 19 families/children, 8 special categories) with combined official capacity of **~7,092** people, supplemented by **~250 temporary winter tents** (~2,500 people).
- **Unsheltered population:** **154,369** counted in the Aug 2024 SAM:BKS headcount (**~300,000** estimated).
- **Mortality impact:** NGOs (Centre for Holistic Development) reported **470+ cold-related homeless deaths** between 15 Nov 2024 and 10 Jan 2025.

The bottleneck is **not** donations; it is **last-mile coordination without duplication or misrouting**:
1. Two volunteers drive to pick up the same donated bundle (double-claims).
2. Multiple groups over-supply one shelter while women's/family shelters receive nothing.
3. Shelter needs shift mid-route after another group delivers or headcount spikes on a cold night.
4. Connectivity drops in basement parking lots, under flyovers, and in dense old-city lanes.

**North Star Metric (NSM):** *Weekly Verified Warm Deliveries (WVWD)* — the number of warm items confirmed received by a shelter **against an open need**, **within 48 hours of that need being posted**, per week.

---

## 2. Product Strategy Foundations (The Books Applied)

The PRD (`01-product-strategy.md`), architecture (`02-architecture.md`), and decision log (`04-decision-log.md`) explicitly operationalize two product management frameworks:

### 2.1 Marty Cagan — *Inspired: How to Create Tech Products Customers Love* (2nd ed.)

| Concept in *Inspired* | How Blanket Run Applied It | Evidence in Docs & Repo |
|---|---|---|
| **The Four Risks** (Value, Usability, Feasibility, Business Viability) + **Ethics** (Ch. 33) | Every backlog item (`F1`–`F19`) is tagged with its riskiest assumption. Ethics ("should we build it?") drove zero beneficiary PII and women's shelter address protection (`K7`). | PRD §2.1, §12.1, §21; `AdminService.createShelter` stamps `addressVisibility: "CLAIM_ONLY"` |
| **Discovery vs. Delivery & Early Feasibility Spikes** (Ch. 8, "If the first time your developers see an idea is at sprint planning, you have failed") | Before building UI or AWS deployment glue, **Slice A** implemented Spike 1 (`ClaimConcurrencyTest`: 50 concurrent threads racing one bundle over embedded DynamoDB Local) as production-grade code. | PRD §19.3; `ClaimConcurrencyTest.java`; `BUILD_LOG.md` Slice A |
| **Opportunity Assessment** (Ch. 35) | Formalized Business Objective, 4 Key Results (≥80% in 48h, <5% wasted trips, 0 double-claims, <24h median fulfillment), Customer Problem, and Target Market. | PRD §8 |
| **Story Mapping** (Ch. 38) | Horizontal user backbone (`Onboard → Log supply → Post need → Find run → Claim → Pick up → Travel → Deliver → Report`) sliced into R1 (MVP), R1.5 (AI), R2, R3. | PRD §13.1 |
| **Concierge & Wizard-of-Oz Testing** (Ch. 42) | Phase 0 discovery plan pairs customer interviews with joining a live Delhi winter collection camp and a Google Sheet + WhatsApp dry run before production rollout. | PRD §19.1–19.2 |
| **Product Principles as Trade-off Tie-Breakers** (Ch. 27) | Seven explicit rules (e.g., *Correct stock beats fast UI*; *Shelter's current need wins over volunteer convenience*; *Under-served shelters get priority*; *AI suggests, humans decide*). | PRD §7.3 |
| **Outcome-Based Roadmaps & Real Hard Dates** (Ch. 22–23) | Roadmap organized as Now / Next / Later outcomes anchored to the single external hard date: the **15 Nov – 15 Mar Delhi Winter Action Plan**. | PRD §20 |
| **Holistic Product (Offline Experience)** | Physical bag codes (`pointCode-XXXX`), handover confirmation, and physical-truth overrides are designed alongside software. | PRD §2.1, §14.3 R10; `InventoryService.java` |

### 2.2 Dr. Marily Nika — *Building AI-Powered Products*

| Concept in *Building AI-Powered Products* | How Blanket Run Applied It | Evidence in Docs & Repo |
|---|---|---|
| **"AI Might Not Be the Answer"** (Ch. 5) | Stock accuracy, claiming, and matching scores are **100% deterministic code** (`ClaimService.java`, `scorer.py`). AI is strictly scoped to messy Hinglish text parsing, human-readable explanations, and demand regression—each with a non-AI fallback. | PRD §2.2, §16.1; `scorer.py` |
| **Build vs. Buy Matrix** (Ch. 5) | **Buy** foundation models (Amazon Bedrock **Claude Haiku 4.5**) because AI is secondary and there is no ML team. **Build** the thin OLS regression/heuristic forecaster (`services/forecast/`) using own demand + Open-Meteo data. | PRD §2.2; ADR-008; `regression.py` |
| **Grounding vs. Fine-Tuning vs. RAG** (Ch. 5) | Uses **grounding** (tool-use JSON schema + live shelter catalog) rather than fine-tuning or a vector DB for MVP; RAG reserved for Phase 3 SOP assistant. | PRD §2.2; `02-architecture.md §9` |
| **The AI Product Metric Blend** (Ch. 6) | Combines **North Star** (WVWD), **Product Health** (active volunteers/shelters, CSAT), **System Health** (API p95 < 500ms, 5xx < 0.5%, DLQ = 0), **Guardrails** (`G1`–`G17`), and **AI Proxy Metrics** (F1 ≥ 0.9, parse confirm-without-edit ≥ 85%, MAPE ≤ 25%). | PRD §9–11; `observability-stack.ts`; `Emf.java` |
| **Human-in-the-Loop & Agent Autonomy Levels** (Ch. 8) | AI stays at **Suggest / Draft** autonomy: `intake.py` outputs a draft for human confirmation; `matching.py` ranks/explains options for the volunteer to claim. AI never commits stock or claims autonomously. | PRD §2.2, §7.3 #5, §16.1 |
| **RICE Prioritization** (Ch. 2, Appendix A) | Combined with **Kano** (must-be gate) and **MoSCoW** (release communication) to score `F1`–`F19`, while allowing principled overrides (e.g., offline support `F7`). | PRD §12; ADR-013 |
| **Responsible AI** (Ch. 3) | Zero beneficiary PII collected, phone/email regex stripping before Bedrock (`strip_pii`), evidence containment check (`apply_guardrails` G11), India-only inference (`ap-south-1`/`ap-south-2`), and `aiTrace` auditability. | PRD §16.3; `intake.py` |

---

## 3. AI Tools & Engineering Workflow Used to Build Blanket Run

Blanket Run was designed and built using a **multi-agent AI-assisted engineering workflow**:

1. **Product Strategy, Architecture, and Code Generation (Claude / Anthropic + Superpowers Subagent Workflow):**
   - `03-aws-implementation-guide.md §7.2` explicitly notes asking **Claude** to generate utility classes and tests.
   - The repository contains `docs/superpowers/specs/` (7 design specs) and `docs/superpowers/plans/` (6 implementation plans) built using **Superpowers (`subagent-driven-development`)** on `2026-12-17`, breaking delivery into incremental, test-driven slices (**Slice A through Slice AB** logged in `BUILD_LOG.md`).
   - Every slice underwent an **automated security review pass** (documented in `BUILD_LOG.md`), catching and fixing tenant-spoofing IDORs, Cognito `writeAttributes` privilege escalation, DLQ encryption, reconciliation detect-before-remediate ordering, CAS receipt updates, and separate MFA-required Admin User Pool isolation.

2. **Frontend Design & Codebase Auditing (Antigravity / Gemini + Impeccable):**
   - `.impeccable/hook.cache.json` records sessions using the **Impeccable** frontend design workflow across `web/src/*` (`App.tsx`, `Login.tsx`, `AdminPanel.tsx`, `ShelterPanel.tsx`, `LeadPanel.tsx`, `VolunteerPanel.tsx`, `Dashboard.tsx`, `MfaSetup.tsx` [since removed in favor of inline TOTP in `Login.tsx`]) and CDK stacks (`amplify/backend.ts`, `api-stack.ts`, `admin-auth.ts`, `hosting-stack.ts`).
   - **Antigravity (Gemini)** performed the code-to-docs audits (`docs/RECTIFICATION-SPEC.md` and `docs/RECTIFICATION-AUDIT.md`), triggering the P0 rectification commits (`4eea2ee`, `8856e37`) and this comprehensive system documentation.

3. **In-Product AI Runtime:**
   - **Amazon Bedrock — Claude Haiku 4.5** via the India geographic cross-region inference profile (`in.anthropic.claude-haiku-4-5-20251001-v1:0`), routing solely between Mumbai (`ap-south-1`) and Hyderabad (`ap-south-2`).

---

## 4. System & AWS Architecture Diagrams

### 4.1 Deployed AWS Architecture (Actual Repo State at `e3486ad`)

```mermaid
flowchart TB
  subgraph Client["Client: React + Vite SPA (web/)"]
    UI["Login · Dashboard · AdminPanel<br/>ShelterPanel · LeadPanel · VolunteerPanel"]
    CFG["Runtime /config.json<br/>(written by cloudshell-deploy.sh)"]
    OFF["Offline Outbox modules (unit-tested,<br/>not yet wired to UI): db.ts + outbox.ts"]
    UI --- CFG
  end

  subgraph Edge["AWS Edge & Identity"]
    CF["CloudFront + Private S3<br/>(WebStack / hosting-stack.ts)"]
    POOL_MAIN["Cognito Main User Pool<br/>(LEAD / SHELTER / VOLUNTEER)<br/>MFA Optional · Opt-in SES"]
    POOL_ADMIN["Cognito Admin User Pool<br/>(ADMIN only · Self-signup OFF)<br/>MFA REQUIRED (TOTP)"]
    APIGW["API Gateway REST (/v1)<br/>Throttled 50 rps / 100 burst"]
  end

  subgraph ApiLambdas["ApiStack Lambdas (Java 21 · ARM64 · 1024MB · SnapStart 'live' aliases)"]
    ADMIN_FN["AdminFn<br/>(/admin/shelters, points, users)"]
    NEEDS_FN["NeedsFn · NeedsGetFn · NeedsOpenFn<br/>NeedsPatchFn · NeedsReceiptFn"]
    INV_FN["InventoryFn<br/>(POST /bundles)"]
    RUNS_FN["ClaimFn · PickupFn · DeliveryFn · RedirectFn<br/>ReleaseFn · RunGetFn · RunsMineFn<br/>RunsActiveFn · BundleBoardFn"]
    EXPIRE_FN["ExpireFn<br/>(+ SQS ExpireDlq)"]
    RECON_FN["ReconciliationFn<br/>(5-min EventBridge rate rule)"]
  end

  subgraph Data["DataStack (DynamoDB On-Demand · PITR ON · Streams on 4 tables)"]
    T_RUNS[("RunsTable<br/>PK/SK + GSI1 + GSI2 + sparse GSI3")]
    T_IDEM[("IdempotencyTable<br/>(defined, not yet wired)")]
    T_NEEDS[("NeedsTable<br/>PK/SK + GSI1")]
    T_INV[("InventoryTable<br/>PK/SK + GSI1")]
    T_ORG[("OrgTable<br/>PK/SK + GSI1")]
    T_FC[("ForecastTable")]
    T_INT[("IntakeTable")]
    T_NOTIF[("NotifTable")]
  end

  subgraph Events["EventsStack (Transactional Outbox Backbone)"]
    PUB["4x StreamPublisher Lambdas<br/>(Python 3.12 · Batch 25 · DLQ)"]
    EB["EventBridge Custom Bus<br/>(blanketrun-<addr> + 365d Archive)"]
    PROJ["ProjectorFn (Java 21)<br/>ProjectionLambda -> RunsProjector"]
    NOTIF_FN["NotificationFn (Python 3.12)<br/>routing.py + throttle.py"]
    DLQ["SQS EventsDlq<br/>(KMS_MANAGED + enforceSSL)"]
  end

  subgraph Jobs["JobsStack (Python 3.12 · ARM64)"]
    FC_FN["ForecastFn (15:30 UTC nightly)<br/>Open-Meteo -> ForecastTable"]
    INT_FN["IntakeFn (Bedrock Claude Haiku 4.5<br/>India profile · no API route yet)"]
  end

  subgraph Ops["ObservabilityStack & Scheduling"]
    SCHED["EventBridge Scheduler<br/>(LeaseScheduleGroup -> ExpireFn live)"]
    CW["CloudWatch Dashboard<br/>'BlanketRun-Guardrails' + 5 Alarms"]
    SNS["SNS AlarmsTopic -> Email"]
  end

  UI -->|HTTPS| CF
  UI -->|Staff auth| POOL_MAIN
  UI -->|Admin MFA auth| POOL_ADMIN
  UI -->|REST + Cognito ID Token| APIGW

  APIGW -->|CognitoAuthz| NEEDS_FN & INV_FN & RUNS_FN
  APIGW -->|AdminAuthz| ADMIN_FN

  ADMIN_FN --- POOL_MAIN & POOL_ADMIN & T_NEEDS & T_INV & T_RUNS
  NEEDS_FN --- T_NEEDS
  INV_FN --- T_INV
  RUNS_FN --- T_RUNS
  RUNS_FN -->|CreateSchedule| SCHED
  SCHED -->|at leaseExpiresAt| EXPIRE_FN
  EXPIRE_FN --- T_RUNS
  RECON_FN --- T_RUNS

  T_RUNS & T_NEEDS & T_INV & T_ORG -. DDB Streams .-> PUB
  PUB --> EB
  EB -->|blanketrun.*| PROJ --- T_RUNS
  EB -->|user-facing events| NOTIF_FN --- T_NOTIF
  PUB & PROJ -. failed .-> DLQ
  EXPIRE_FN -. failed .-> Ops

  FC_FN --- T_FC
  FC_FN -->|HTTPS| OM["Open-Meteo API"]
  INT_FN --- T_INT
  INT_FN -->|Converse| BED["Amazon Bedrock (Mumbai/Hyd)"]

  RUNS_FN & RECON_FN -. EMF stdout .-> CW
  APIGW & DLQ -.-> CW --> SNS
```

> **Static architecture diagram originally uploaded with the docs:** `media_1797763004290_a5e7bce1.png` (and `02-architecture.md §1.2`) depicts the full target state including **AppSync Events** WebSockets, **Firehose → S3 Event Lake + Athena**, **API Gateway routes for Intake/Matching**, and **Amplify Hosting**. Section 5 below maps every difference between the target design and what is currently wired on `main`.

### 4.2 Run Lifecycle State Machine (Implemented vs. Target)

```mermaid
stateDiagram-v2
  [*] --> AVAILABLE: Lead creates bundle (Inventory -> EventBridge -> ALLOC#)
  AVAILABLE --> CLAIMED: Volunteer claims atomically (ClaimService)
  CLAIMED --> AVAILABLE: 60m lease expires (ExpireService) or Volunteer releases (ReleaseService)
  CLAIMED --> PICKED_UP: Lead confirms physical handover (PickupService)
  PICKED_UP --> REDIRECTED: Volunteer redirects whole bundle to another open need (RedirectService)
  PICKED_UP --> DELIVERED: Volunteer marks delivered (DeliveryService)
  REDIRECTED --> DELIVERED: Volunteer marks delivered (DeliveryService)
  DELIVERED --> [*]

  note right of PICKED_UP
    PRD §14.2 also specifies:
    - RETURNED (PICKED_UP -> RETURNED -> AVAILABLE) [Deferred]
    - Split/partial redirect (qtyMin < runQty) [Deferred]
  end note
```

### 4.3 Complete 4-Party End-to-End Flow (Sequence Diagram)

```mermaid
sequenceDiagram
  autonumber
  actor OP as Platform Operator
  actor AD as NGO Admin (MFA Pool)
  actor SH as Shelter (Main Pool)
  actor LD as Collection Lead (Main Pool)
  actor VL as Volunteer (Main Pool)
  participant API as API Gateway + Lambdas
  participant DB as DynamoDB (Needs/Inv/Runs)
  participant EB as Streams -> Publisher -> EventBridge -> Projector
  participant SCH as Scheduler + ExpireFn

  Note over OP,AD: Phase 0 — Org Bootstrap & Provisioning
  OP->>AD: scripts/create-org.sh (creates 1st ADMIN in AdminPool, temp pwd)
  AD->>API: Admin sign-in -> change pwd -> scan TOTP QR -> MFA code
  AD->>API: POST /admin/shelters (SH1), /admin/points (POINT1), /admin/users (SHELTER, LEAD, VOLUNTEER)
  API->>DB: Writes SHELTER#SH1 (NeedsTable), POINT#POINT1 (InventoryTable), VOL#sub (RunsTable) + Cognito

  Note over SH,EB: Phase 1 — Demand & Supply Creation
  SH->>API: POST /needs {shelterId: SH1, BLANKET, 10, TONIGHT} (< 4 PM IST)
  API->>DB: NeedsTable: Put NEED# + GSI1PK=ORG1#DEL#OPEN + lastEvent=NeedPosted
  DB-->>EB: Stream -> Publisher -> EventBridge -> ProjectorFn -> Put PLEDGE# (remaining=10)

  LD->>API: GET /needs/open (sees SH1 TONIGHT need sorted first)
  LD->>API: POST /bundles {pointId: POINT1, BLANKET, 20}
  API->>DB: InventoryTable: Put BUNDLE# + code P1-XXXX + lastEvent=BundleCreated
  DB-->>EB: Stream -> Publisher -> EventBridge -> ProjectorFn -> Put ALLOC# (AVAILABLE, sparse GSI3)

  Note over VL,SCH: Phase 2 — Atomic Claim & Lease
  VL->>API: GET /needs/open + GET /bundles (sees open need & available bundle)
  VL->>API: POST /runs/claims {bundleId, needId, qtyMin: 0}
  API->>DB: TransactWriteItems: ALLOC->CLAIMED (remove GSI3), PLEDGE remaining-=10, VOL activeClaims+=1, Put RUN#
  API->>SCH: Create one-time schedule expire-<runId> at T+60m (target: ExpireFn:live)
  API-->>VL: 201 {runId, state: CLAIMED, leaseExpiresAt}

  Note over LD,SH: Phase 3 — Handover, Optional Redirect & Delivery
  LD->>API: GET /runs/active -> POST /runs/{runId}/pickup
  API->>DB: RUN# state CLAIMED -> PICKED_UP + lastEvent=RunPickedUp
  opt Mid-route need change
    VL->>API: POST /runs/{runId}/redirect {newNeedId, qtyMin: 0}
    API->>DB: TransactWriteItems: old PLEDGE released, new PLEDGE claimed, RUN# -> REDIRECTED
  end
  VL->>API: POST /runs/{runId}/delivery
  API->>DB: TransactWriteItems: RUN# -> DELIVERED, ALLOC# -> DONE, VOL# activeClaims -= 1
  SH->>API: POST /needs/{needId}/receipts {qty: 10}
  API->>DB: NeedsTable: received += 10 -> received >= requested -> status=FULFILLED (remove GSI1)
```

---

## 5. AWS Stack: Designed vs. Implemented in Code

This table maps every AWS service planned in `02-architecture.md §2` (plus new services added during implementation) against its exact status in commit `e3486ad`.

| # | AWS Service | Planned Role (`02-architecture.md`) | Actual Status in Repo (`e3486ad`) | Exact Code Location & Config |
|---|---|---|---|---|
| 1 | **IAM Identity Center / SSO** | Console/CLI login without root keys | Operational setup (runbook) | `docs/DEPLOY-RUNBOOK.md §1` |
| 2 | **AWS Budgets** | $5 / $10 / $25 cost alerts (G17) | Manual / CLI setup (not in CDK) | `docs/DEPLOY-RUNBOOK.md §1` |
| 3 | **AWS Amplify Gen 2** | Backend IaC + frontend hosting | **Backend IaC implemented** (`backend.ts` + `ampx sandbox`); hosting moved to custom S3+CloudFront (`WebStack`) | `amplify/backend.ts`, `package.json` (`@aws-amplify/backend` `1.16.1`), `scripts/cloudshell-deploy.sh` |
| 4 | **AWS CDK** | Service stacks | **Implemented** (`aws-cdk-lib` `2.189.1`) | `amplify/stacks/*.ts`, `tsconfig.json` |
| 5 | **AWS CloudFormation** | Provisioning engine | Generated by Amplify/CDK at deploy | `npx ampx sandbox --once` |
| 6 | **Amazon Cognito** | 1 pool, 4 groups | **Upgraded to 2 pools**: Main pool (`LEAD`, `SHELTER`, `VOLUNTEER`, optional TOTP, `writeAttributes=['email']`, `custom:shelterId`) + **AdminAuthStack** (`ADMIN` only, self-signup OFF, **MFA REQUIRED**, 1d temp pwd) | `amplify/auth/resource.ts`, `amplify/stacks/admin-auth.ts`, `amplify/backend.ts` |
| 7 | **Amazon API Gateway (REST)** | REST API + Cognito authorizer | **Implemented (18 routes)** with two authorizers (`CognitoAuthz` for main pool, `AdminAuthz` for admin pool), X-Ray tracing, metrics, 50/100 throttling, CORS `*` | `amplify/stacks/api-stack.ts` |
| 8 | **AWS Lambda** | Java 21 SnapStart + Python 3.12 | **Implemented**: 16 Java Lambdas (ARM64, 1024MB, SnapStart `ON_PUBLISHED_VERSIONS`, invoked via `live` aliases) + 6 Python Lambdas (4 stream publishers, `NotificationFn`, `ForecastFn`, `IntakeFn`) | `amplify/stacks/api-stack.ts`, `events-stack.ts`, `forecast-service.ts`, `intake-service.ts`, `notification-service.ts` |
| 9 | **Amazon DynamoDB** | 1 table per service | **Implemented (8 tables)** with On-Demand billing, PITR ON, `expireAt` TTL, `NEW_AND_OLD_IMAGES` streams on Runs/Needs/Inventory/Org, prod `RETAIN` + deletion protection | `amplify/backend.ts` (`DataStack`), `runs-service.ts`, `needs-service.ts`, `inventory-service.ts`, `org-service.ts`, `forecast-service.ts`, `intake-service.ts`, `notification-service.ts` |
| 10 | **DynamoDB Streams** | Outbox change source | **Implemented & wired** on `RunsTable`, `NeedsTable`, `InventoryTable`, `OrgTable` | `amplify/stacks/events-stack.ts` |
| 11 | **Amazon EventBridge (Bus)** | Custom bus + archive | **Implemented**: per-env bus `blanketrun-<addr>`, 365-day archive for `blanketrun.*`, rule → `ProjectorFn` | `amplify/stacks/events-stack.ts` |
| 12 | **Stream Publisher Lambda** | Generic Python DDB Stream → EventBridge | **Implemented**: `services/stream-publisher/app.py` (anti-spoof allowlist, 10-entry chunking, `batchItemFailures`, `cityId`, stale-event skip) | `services/stream-publisher/app.py`, `amplify/stacks/events-stack.ts` |
| 13 | **EventBridge Scheduler + Rules** | Claim expiry + nightly jobs + recon | **Implemented**: `LeaseScheduleGroup` + `EventBridgeLeaseScheduler` (one-time UTC `at()` self-deleting schedule → `ExpireFn` `live` alias); 5-min rate rule → `ReconciliationFn`; nightly 15:30 UTC cron → `ForecastFn` | `amplify/stacks/api-stack.ts`, `forecast-service.ts`, `EventBridgeLeaseScheduler.java` |
| 14 | **Amazon SQS** | DLQs for async failures | **Implemented**: `EventsDlq` (events/streams) and `ExpireDlq` (async `ExpireFn` alias retries), both `KMS_MANAGED` + `enforceSSL` + 14d retention | `amplify/stacks/events-stack.ts`, `api-stack.ts` |
| 15 | **AWS AppSync Events** | Live WebSocket pub/sub | **Not wired in CDK yet** (`NotificationFn` has `_publish_appsync` stub without `EVENTS_HTTP_URL` or `EventApi` construct) | `services/notification/app.py`, `amplify/stacks/notification-service.ts` |
| 16 | **Amazon Bedrock** | Claude Haiku 4.5 India profile | **IAM + `IntakeFn` deployed** (`MODEL_ID` `in.anthropic.claude-haiku-4-5-20251001-v1:0`, IAM for profile + `ap-south-1`/`ap-south-2` FM ARNs), **not yet exposed via API Gateway** | `amplify/stacks/intake-service.ts`, `services/ai-intake/intake.py` |
| 17 | **Amazon S3 + CloudFront** | Hosting + photos + data lake | **Hosting implemented (`WebStack`)**: private S3 + CloudFront OAC + SPA 403/404 rewrite. **Photos bucket & S3 event lake not wired yet** | `amplify/stacks/hosting-stack.ts` |
| 18 | **Amazon Data Firehose** | Bus → S3 Parquet event lake | **Not wired yet** | Planned in `02-architecture.md §2` |
| 19 | **Amazon Athena** | SQL for WVWD & fairness G4/G5 | **SQL scripts written** (`00-create-table.sql`, `wvwd.sql`, `fairness.sql`); awaits Firehose → S3 lake | `analytics/athena/*.sql` |
| 20 | **SSM Parameter Store** | Feature flags & modelId | **Not wired yet** (`IntakeFn` currently uses `MODEL_ID` env var; matching weights hardcoded in `scorer.py`) | `amplify/stacks/intake-service.ts` |
| 21 | **Amazon CloudWatch** | Logs, EMF metrics, alarms, dashboard | **Implemented**: Dashboard `BlanketRun-Guardrails`, 5 alarms (`G1IntegrityAlarm`, `G13ClaimLatencyAlarm`, `G14ErrorRateAlarm`, `DlqDepthAlarm`, `ExpireDlqDepthAlarm`), `Emf.java` emitting `ClaimSucceeded`/`ClaimConflict`/`IntegrityViolation` | `amplify/stacks/observability-stack.ts`, `Emf.java` |
| 22 | **AWS X-Ray** | Distributed tracing | **Partially enabled**: `tracingEnabled: true` on API Gateway REST stage; Lambda active tracing not enabled in `api-stack.ts` | `amplify/stacks/api-stack.ts` |
| 23 | **Amazon SNS** | Ops alarm emails | **Implemented**: `AlarmsTopic` with conditional `EmailSubscription(ALARM_EMAIL)` | `amplify/stacks/observability-stack.ts` |
| 24 | **Amazon SES** | Production user invite emails | **Implemented (opt-in)**: when `SES_FROM_EMAIL` is set, Main Cognito Pool switches `emailSendingAccount: 'DEVELOPER'` via SES (`cloudshell-deploy.sh` runs `verify-email-identity`) | `amplify/backend.ts`, `scripts/cloudshell-deploy.sh` |
| 25–28 | **Location Service, WAF, Transcribe, End User Messaging** | Geocoding (Ph. 1/3), WAF/Voice/WhatsApp (Ph. 2) | **Deferred (Phase 2/3)** | PRD §13.1, §16.2 |

---

## 6. Complete End-to-End Flow for All Parties

### Party 0: Platform Operator (Deployment & Org Onboarding)
1. **Deploy Infrastructure (`scripts/cloudshell-deploy.sh` or `scripts/deploy.sh`):**
   - Clones `https://github.com/amitgrover07/BlanketRun.git` to `/tmp/blanketrun/repo` (avoids CloudShell `$HOME` 1 GB limit).
   - Builds all 4 Maven shaded fat JARs (`runs-1.0.0.jar`, `needs-1.0.0.jar`, `inventory-1.0.0.jar`, `org-1.0.0.jar`) using `./mvnw -DskipTests package`.
   - Bootstraps CDK (`aws-cdk@2.1151.0`), verifies SES sender if `SES_FROM_EMAIL` is set, and runs `npx ampx sandbox --once` to deploy all 8 stacks and emit `amplify_outputs.json`.
   - Builds `web/` (`vite build`), generates runtime `web/dist/config.json` (injecting `apiUrl`, `userPoolId`, `userPoolClientId`, `adminUserPoolId`, `adminUserPoolClientId`, `region`), syncs `web/dist` to S3 `WebBucket`, and invalidates CloudFront (`/*`).
2. **Create a Tenant / Organisation (`scripts/create-org.sh`):**
   - Because in-app admins are pinned to their own JWT `custom:orgId`, a **new NGO/tenant** (`ORG_ID`) is bootstrapped by creating its first `ADMIN` user in `adminUserPoolId` (`SUPPRESS` email, random non-permanent password, `ADMIN` group, `custom:orgId`, `custom:cityId`, `custom:status=APPROVED`). The operator hands that one-time password to the first admin out-of-band.
3. **Optional Demo Seeding (`scripts/seed-demo.sh`) & Backfill (`scripts/backfill-open-needs.sh`):**
   - Seeds `admin-test@example.com` (Admin Pool), `shelter-test@example.com` (bound to `SH1`), `lead-test@example.com`, `volunteer-test@example.com`, plus `SHELTER#SH1`, `POINT#POINT1`, and `VOL#<sub>`.
   - `backfill-open-needs.sh` adds `GSI1PK`/`GSI1SK` to legacy `OPEN` needs missing open-board index keys.
4. **Teardown (`scripts/teardown.sh`):**
   - Runs `npx ampx sandbox delete --yes` to remove all sandbox stacks cleanly.

---

### Party 1: NGO Administrator (`ADMIN` — Separate MFA-Required Pool)
1. **Authentication (`Login.tsx` + `amplify.ts` + `admin-auth.ts`):**
   - Clicks **Admin sign-in**, which switches `Amplify.configure` to `adminUserPoolId`.
   - First login forces: (a) replacing the temporary password (`CONFIRM_SIGN_IN_WITH_NEW_PASSWORD_REQUIRED`), and (b) scanning a locally generated **TOTP QR code** (`qrcode` package, `CONTINUE_SIGN_IN_WITH_TOTP_SETUP`) and entering a 6-digit code. Subsequent logins require a fresh TOTP code (`CONFIRM_SIGN_IN_WITH_TOTP_CODE`).
2. **Provisioning (`AdminPanel.tsx` → `AdminLambda.java` → `AdminService.java`):**
   - **Add Shelter (`POST /admin/shelters`):** Writes `SHELTER#<id> / META` directly into `NeedsTable` (`condition: attribute_not_exists(PK)`) with `orgId`, `cityId`, `name`, `type` (`GENERAL|WOMEN|FAMILY|CHILDREN|MEN`), and `addressVisibility = "CLAIM_ONLY"`.
   - **Add Collection Point (`POST /admin/points`):** Writes `POINT#<id> / META` into `InventoryTable` (`attribute_not_exists(PK)`) with `orgId`, `cityId`, `name`, `pointCode`.
   - **Add Staff / Admin (`POST /admin/users`):**
     - Validates `SHELTER` role requires `shelterId` **owned by the admin's `orgId`** (`admin.shelterOrg(shelterId)`, closing cross-tenant IDOR).
     - Routes `ADMIN` users to `adminPoolId` (`MessageActionType.SUPPRESS`, 1-day temp password never emailed) and `LEAD`/`SHELTER`/`VOLUNTEER` to `userPoolId` (Cognito emails invite, 7-day temp password).
     - Assigns Cognito group + `custom:orgId`, `custom:cityId`, `custom:status=APPROVED` (+ `custom:shelterId` for `SHELTER`).
     - For `VOLUNTEER`, creates `VOL#<sub> / META` in `RunsTable` with `activeClaims=0`, `maxClaims` (`1..20`, default `3`).
   - **View Tenant Directory (`GET /admin/shelters|points|users`):** Lists shelters, points, and users across both Cognito pools filtered strictly to `custom:orgId`.

---

### Party 2: Shelter Coordinator (`SHELTER` — Main Pool, Bound to `custom:shelterId`)
1. **Sign-in & Dashboard (`Dashboard.tsx`):**
   - Signs in via main Cognito pool (changes 7-day temp password on first login). Sees tiles: **Needs posted**, **Still open**, **Open · tonight**, **Overdue (SLA)**, and **Units received**.
2. **Post a Need (`ShelterPanel.tsx` → `POST /needs` → `NeedsLambda` → `NeedsService.postNeeds`):**
   - Enforces `SHELTER` group, `custom:status == APPROVED`, `custom:shelterId` presence & match, and shelter `orgId` match.
   - **4 PM IST Cutoff:** If urgency is `TONIGHT`, both `ui.tsx` (`canPostTonight()`) and `NeedsLambda` (`NeedsService.tonightAllowed` in `Asia/Kolkata`) reject postings at or after 16:00 IST (`422 TONIGHT_CUTOFF`) because `TONIGHT` needs are due by IST midnight.
   - Writes `PK = SHELTER#<shelterId>`, `SK = NEED#<needId>`, `GSI1PK = <orgId>#<cityId>#OPEN`, `GSI1SK = <urgencyRank>#<createdAt>#<needId>`, plus `lastEvent = "NeedPosted"` and `lastEventData`.
   - **Async projection:** DynamoDB Stream → `stream-publisher` → EventBridge → `ProjectionLambda` → `RunsProjector` writes `PLEDGE#<needId>` (`requested`, `pledged=0`, `received=0`, `remaining=requested`, `status=OPEN`).
3. **Track Needs, SLA & Receipts (`GET /needs?shelterId=...`, `POST /needs/{needId}/receipts`, `PATCH /needs/{needId}`):**
   - **Urgency & SLA Badges (`ui.tsx`):** `TONIGHT` is due at IST midnight (`endOfIstDay`); `48H` at +48h; `WEEK` at +7 days. Displays countdown (`5h left`), turns amber inside the last 25% (min 6h), and red (`OVERDUE`) past deadline.
   - **Confirm Receipt (`NeedsReceiptLambda` → `NeedsService.confirmReceipt`):** Atomically increments `received += qty`. If `received >= requested` while `status == OPEN`, flips `status` to `FULFILLED` and `REMOVE GSI1PK, GSI1SK` so the met need drops off org-wide Lead and Volunteer boards automatically.
   - **Cancel Need (`NeedsPatchLambda` → `NeedsService.cancelNeed`):** Optimistic-locked (`version = :v`, returning `409 STALE_NEED` on mismatch); sets `status = CANCELLED`, `REMOVE GSI1PK, GSI1SK`, and emits `NeedCancelled` outbox fields (which updates `PLEDGE#` via `RunsProjector`).

---

### Party 3: Collection Point Lead (`LEAD` — Main Pool, Org-Wide Scope)
1. **View Org Demand (`LeadPanel.tsx` Step 1 → `GET /needs/open` → `NeedsOpenLambda` → `NeedsOpenQueryService`):**
   - Queries `NeedsTable` `GSI1` (`<orgId>#<cityId>#OPEN`), returning open needs sorted by `urgencyRank` (`TONIGHT` → `48H` → `WEEK`) then oldest-first, with `Remaining` and `Age / SLA` warnings.
   - Clicking a row auto-populates the bundle creation form with `itemType`, `size`, and `requested` qty.
2. **Register Supply Bundle (`LeadPanel.tsx` Step 2 → `POST /bundles` → `InventoryLambda` → `InventoryService.createBundle`):**
   - Verifies `LEAD` group, `APPROVED` status, and that `pointId` exists in `InventoryTable` under the caller's `orgId` (`404 UNKNOWN_POINT` / `403 FORBIDDEN`).
   - Generates `bundleId = "b_" + Ulid.next()`, physical bag code `pointCode + "-" + 4-digit random` (e.g., `P1-4821`), `qtyTotal`, `physicalStatus = "AT_POINT"`, and `lastEvent = "BundleCreated"`.
   - **Async projection:** DynamoDB Stream → `stream-publisher` → EventBridge → `ProjectionLambda` → `RunsProjector` creates `ALLOC#<bundleId>` with `status = AVAILABLE` and **sparse `GSI3`** (`GSI3PK = AVAIL#<orgId>`, `GSI3SK = <bundleId>`).
3. **Confirm Physical Pickup (`LeadPanel.tsx` Step 3 → `GET /runs/active` & `POST /runs/{runId}/pickup`):**
   - Polls `RunsActiveLambda` (`CLAIMED`, `PICKED_UP`, `REDIRECTED` runs in org).
   - Selects a `CLAIMED` run and clicks **Confirm pickup** (`PickupLambda` restricts this endpoint to `LEAD` only until pickup-code delivery/verification is added).
   - `PickupService.pickup` atomically updates `RUN#<runId>` (`CLAIMED -> PICKED_UP`, `GSI2SK = PICKED_UP`, `updatedAt`, `lastEvent = "RunPickedUp"`).

---

### Party 4: Volunteer Driver (`VOLUNTEER` — Main Pool, Object-Scoped)
1. **Browse Needs & Available Bundles (`VolunteerPanel.tsx` Steps 1–2):**
   - Fetches `GET /needs/open` (`NeedsOpenLambda`) and `GET /bundles` (`BundleBoardLambda` → `BundleBoardQueryService` querying sparse `GSI3` `AVAIL#<orgId>` — guaranteed consistent with the claim transaction).
2. **Atomic Claim (`VolunteerPanel.tsx` Step 3 → `POST /runs/claims` → `ClaimLambda` → `ClaimService.claim`):**
   - Verifies `VOLUNTEER` group, `APPROVED` status, and org ownership of `ALLOC#`, `PLEDGE#`, and `VOL#`.
   - Executes a **single 4-item `TransactWriteItems`** on `RunsTable`:
     1. `ALLOC#<bundleId>`: `status = CLAIMED`, `runId`, `version + 1`, **`REMOVE GSI3PK, GSI3SK`** — *Condition:* `#s = AVAILABLE`.
     2. `PLEDGE#<needId>`: `pledged += q`, `remaining -= q`, `version + 1` — *Condition:* `#s = OPEN AND remaining >= q AND orgId = :org`.
     3. `VOL#<userId>`: `activeClaims += 1` — *Condition:* `activeClaims < maxClaims AND orgId = :vorg`.
     4. `Put RUN#<runId>`: `state = CLAIMED`, `leaseExpiresAt = now + 60m`, `pickupCodeHash`, `GSI1PK/SK`, `GSI2PK/SK`, `lastEvent = "RunClaimed"`, `lastEventData` — *Condition:* `attribute_not_exists(PK)`.
   - On `TransactionCanceledException`, `ConflictMapper` maps cancellation index `[0..3]` to `409` (`BUNDLE_TAKEN`, `NEED_FILLED`, `CLAIM_LIMIT_REACHED`, `DUPLICATE_RUN`) and `Emf.count("BlanketRun", "ClaimConflict", 1)` emits a CloudWatch metric.
   - On success, `EventBridgeLeaseScheduler` schedules a one-time self-deleting `expire-<runId>` job for `leaseExpiresAt` and `Emf` emits `ClaimSucceeded`.
3. **Manage My Runs (`VolunteerPanel.tsx` → `GET /runs/mine` → `RunsMineLambda`):**
   - **Release (`POST /runs/{runId}/release` → `ReleaseLambda` → `ReleaseService`):** Owner-checked (`volunteerId == sub`); atomically sets `RUN` `CLAIMED -> RELEASED`, restores `ALLOC` to `AVAILABLE` (+ restores `GSI3PK/SK`), restores `PLEDGE` (`pledged -= q`, `remaining += q`, guarded `pledged >= q`), and decrements `VOL.activeClaims`.
   - **Mid-Route Redirect (`POST /runs/{runId}/redirect` → `RedirectLambda` → `RedirectService`):** Allowed **only** while `state == PICKED_UP` (prevents bypassing pickup). Moves full run quantity atomically from `oldNeedId` (`pledged -= q, remaining += q`) to `newNeedId` (`OPEN AND remaining >= q AND orgId = :org`), setting `RUN` `state = REDIRECTED`, `needId = newNeedId`, `GSI2PK = NEED#<newNeedId>`, and `lastEvent = "RunRedirected"`.
   - **Mark Delivered (`POST /runs/{runId}/delivery` → `DeliveryLambda` → `DeliveryService`):** UI enables button **only** when `state` is `PICKED_UP` or `REDIRECTED` (preventing `409` on `CLAIMED`). Backend checks ownership and `#st IN (:picked, :redirected)`, sets `RUN -> DELIVERED`, `ALLOC -> DONE`, `VOL.activeClaims -= 1` (guarded `activeClaims >= 1`), and writes `RunDelivered`.

---

### Automated Background Actors (Async & Scheduled)
1. **Lease Expiry (`ExpireLambda` → `ExpireService`):** Triggered by EventBridge Scheduler at `leaseExpiresAt`. Conditionally flips `RUN` `CLAIMED -> EXPIRED`, restores `ALLOC` `AVAILABLE` + `GSI3`, restores `PLEDGE`, and decrements `VOL.activeClaims`. Returns no-op `false` only if `RUN` is already past `CLAIMED`; rethrows transient errors so AWS retries (up to 2 times) and sends exhausted failures to `ExpireDlq`.
2. **Self-Healing Reconciliation (`ReconciliationLambda` → `ReconciliationService`):** Runs every **5 minutes** (`events.Schedule.rate(Duration.minutes(5))`).
   - *Pass 1 (Detect):* Scans `RUN#` for `>1` active (`CLAIMED`/`PICKED_UP`/`REDIRECTED`) run per bundle, and scans `PLEDGE#` for `remaining != requested - pledged - received`, `pledged < 0`, or `remaining < 0`. Emits `IntegrityViolation` EMF metric + `INTEGRITY_VIOLATION` log.
   - *Pass 2 (Remediate):* Expires any overdue `CLAIMED` run, isolating per-run exceptions into `Report.failed` so one broken item cannot abort the sweep.
3. **Stream Publisher (`services/stream-publisher/app.py`):** Reads DynamoDB Streams (`RunsTable`, `NeedsTable`, `InventoryTable`, `OrgTable`), skips non-event writes and unchanged `lastEventData`, validates `lastEvent` against `ALLOWED_DETAIL_TYPES`, adds `eventId`, `occurredAt`, `orgId`, `cityId`, and chunks `PutEvents` calls in batches of 10 with `batchItemFailures`.
4. **Nightly Forecast (`ForecastFn` → `services/forecast/forecast.py`):** Runs daily at 15:30 UTC (21:00 IST), calls Open-Meteo for `central`/`south`/`north` Delhi centroids, calculates `cold_night_card`, writes `FORECAST#<zone>`, and emits `ForecastUpdated`.

---

## 7. API Gateway Routes, Lambda Handlers & DynamoDB Data Model

### 7.1 Complete REST API Catalog (`amplify/stacks/api-stack.ts`)

| Method | Path | Authorizer | Required Group(s) | Lambda (`live` alias) | Service / Read-Only? |
|---|---|---|---|---|---|
| `POST` | `/runs/claims` | `CognitoAuthz` (Main) | `VOLUNTEER` | `ClaimFn` (`ClaimLambda`) | `ClaimService` (RW `RunsTable`) |
| `GET` | `/runs/mine` | `CognitoAuthz` (Main) | Any authenticated | `RunsMineFn` (`RunsMineLambda`) | `RunsMineQueryService` (RO `RunsTable`, `sub` from JWT) |
| `GET` | `/runs/active` | `CognitoAuthz` (Main) | `LEAD`, `ADMIN` | `RunsActiveFn` (`RunsActiveLambda`) | `RunsActiveQueryService` (RO `RunsTable`) |
| `GET` | `/runs/{runId}` | `CognitoAuthz` (Main) | Any (`VOLUNTEER` own only; `LEAD`/`ADMIN` any in org) | `RunGetFn` (`RunGetLambda`) | `RunQueryService` (RO `RunsTable`) |
| `POST` | `/runs/{runId}/pickup` | `CognitoAuthz` (Main) | `LEAD` | `PickupFn` (`PickupLambda`) | `PickupService` (RW `RunsTable`) |
| `POST` | `/runs/{runId}/delivery` | `CognitoAuthz` (Main) | `VOLUNTEER` | `DeliveryFn` (`DeliveryLambda`) | `DeliveryService` (RW `RunsTable`) |
| `POST` | `/runs/{runId}/redirect` | `CognitoAuthz` (Main) | `VOLUNTEER` | `RedirectFn` (`RedirectLambda`) | `RedirectService` (RW `RunsTable`) |
| `POST` | `/runs/{runId}/release` | `CognitoAuthz` (Main) | `VOLUNTEER` | `ReleaseFn` (`ReleaseLambda`) | `ReleaseService` (RW `RunsTable`) |
| `POST` | `/needs` | `CognitoAuthz` (Main) | `SHELTER` (`custom:shelterId` match) | `NeedsFn` (`NeedsLambda`) | `NeedsService` (RW `NeedsTable`) |
| `GET` | `/needs` | `CognitoAuthz` (Main) | `SHELTER`, `LEAD`, `ADMIN` | `NeedsGetFn` (`NeedsGetLambda`) | `NeedsQueryService` (RO `NeedsTable`) |
| `GET` | `/needs/open` | `CognitoAuthz` (Main) | `VOLUNTEER`, `LEAD`, `ADMIN` | `NeedsOpenFn` (`NeedsOpenLambda`) | `NeedsOpenQueryService` (RO `NeedsTable`) |
| `PATCH` | `/needs/{needId}` | `CognitoAuthz` (Main) | `SHELTER` (`custom:shelterId` bound) | `NeedsPatchFn` (`NeedsPatchLambda`) | `NeedsService.cancelNeed` (RW `NeedsTable`) |
| `POST` | `/needs/{needId}/receipts` | `CognitoAuthz` (Main) | `SHELTER` (`custom:shelterId` bound) | `NeedsReceiptFn` (`NeedsReceiptLambda`) | `NeedsService.confirmReceipt` (RW `NeedsTable`) |
| `POST` | `/bundles` | `CognitoAuthz` (Main) | `LEAD` | `InventoryFn` (`InventoryLambda`) | `InventoryService` (RW `InventoryTable`) |
| `GET` | `/bundles` | `CognitoAuthz` (Main) | `VOLUNTEER`, `LEAD`, `ADMIN` | `BundleBoardFn` (`BundleBoardLambda`) | `BundleBoardQueryService` (RO `RunsTable` GSI3) |
| `GET`/`POST` | `/admin/shelters` | `AdminAuthz` (**Admin MFA Pool**) | `ADMIN` | `AdminFn` (`AdminLambda`) | `AdminService` (RW `Needs/Inv/Runs` + Cognito) |
| `GET`/`POST` | `/admin/points` | `AdminAuthz` (**Admin MFA Pool**) | `ADMIN` | `AdminFn` (`AdminLambda`) | `AdminService` |
| `GET`/`POST` | `/admin/users` | `AdminAuthz` (**Admin MFA Pool**) | `ADMIN` | `AdminFn` (`AdminLambda`) | `AdminService` + Cognito (`userPool` & `adminPool`) |

### 7.2 DynamoDB Tables & Indexes (`DataStack`)

| Table | PK / SK | GSIs | Stream / TTL | Entities Held |
|---|---|---|---|---|
| **RunsTable** | `PK`, `SK` | **GSI1:** `VOL#<userId>` / `CLAIMED#<createdAt>`<br>**GSI2:** `NEED#<needId>` / `<state>`<br>**GSI3 (sparse):** `AVAIL#<orgId>` / `<bundleId>` | `NEW_AND_OLD_IMAGES`, TTL `expireAt` | `ALLOC#<bundleId>`, `PLEDGE#<needId>`, `VOL#<userId>`, `RUN#<runId>` |
| **IdempotencyTable** | `id` | None | TTL `expiration` | Reserved for Powertools idempotency |
| **NeedsTable** | `PK`, `SK` | **GSI1:** `<orgId>#<cityId>#OPEN` / `<urgencyRank>#<createdAt>#<needId>` | `NEW_AND_OLD_IMAGES`, TTL `expireAt` | `SHELTER#<id>/META`, `SHELTER#<id>/NEED#<needId>` |
| **InventoryTable** | `PK`, `SK` | **GSI1:** `GSI1PK` / `GSI1SK` (defined in CDK; not yet populated by `createBundle`) | `NEW_AND_OLD_IMAGES`, TTL `expireAt` | `POINT#<id>/META`, `POINT#<id>/BUNDLE#<id>` |
| **OrgTable** | `PK`, `SK` | **GSI1:** `GSI1PK` / `GSI1SK` | `NEW_AND_OLD_IMAGES`, TTL `expireAt` | `USER#<id>`, `POINT#<id>`, `SHELTER#<id>` (service layer) |
| **ForecastTable** | `PK`, `SK` | None | TTL `expireAt` | `FORECAST#<zone>` / `<date>` |
| **IntakeTable** | `PK`, `SK` | None | TTL `expireAt` | Reserved for AI draft + `aiTrace` |
| **NotifTable** | `PK`, `SK` | None | TTL `expireAt` | Reserved for push subscriptions & G7 counters |

---

## 8. GitHub Source Code Inventory (Every Module & File)

Repository: [https://github.com/amitgrover07/BlanketRun](https://github.com/amitgrover07/BlanketRun)

- **`amplify/` (IaC & Deployment Stacks):**
  - `amplify/backend.ts` — Assembles `auth`, `AdminAuthStack`, `DataStack`, `ApiStack`, `EventsStack`, `JobsStack`, `ObservabilityStack`, `WebStack`; sets `writeAttributes=['email']`, `TemporaryPasswordValidityDays=7`, opt-in SES `emailConfiguration`, and `amplify_outputs.json` custom outputs.
  - `amplify/auth/resource.ts` — Cognito main pool (`LEAD`, `SHELTER`, `VOLUNTEER`, optional MFA, `custom:orgId/cityId/status/shelterId`).
  - `amplify/stacks/admin-auth.ts` — Separate `AdminUserPool` (`ADMIN`, `selfSignUpEnabled: false`, `Mfa.REQUIRED`, 1-day temp password).
  - `amplify/stacks/api-stack.ts` — 18 REST routes, Java 21 SnapStart `live` aliases, `LeaseScheduleGroup`, `ExpireDlq`, 5-min `ReconciliationSchedule`.
  - `amplify/stacks/events-stack.ts` — Per-env EventBridge bus + 365d archive, KMS-encrypted `EventsDlq`, 4 Python `StreamPublisher` Lambdas, `ProjectorFn` rule.
  - `amplify/stacks/hosting-stack.ts` — Private S3 + CloudFront OAC + SPA 403/404 rewrite.
  - `amplify/stacks/observability-stack.ts` — `BlanketRun-Guardrails` dashboard, 5 CloudWatch alarms, SNS email subscription.
  - `amplify/stacks/{runs,needs,inventory,org,forecast,intake,notification}-service.ts` — Table & service builders.
- **`services/` (Java 21 + Python 3.12 Microservices):**
  - `services/common-java/` — `ApiError`, `Auth`, `Av`, `Emf`, `EventJson`, `Http`, `PickupCode`, `Ulid`, `BundleEventPayload`, `NeedEventPayload`, `UserEventPayload` + `LocalDynamo` test harness.
  - `services/org/` — `AdminLambda`, `AdminService`, `OrgService`, `OrgKeys`, `ApproveUserCommand`, `RegisterPointCommand`, `RegisterShelterCommand`.
  - `services/needs/` — `NeedsLambda`, `NeedsGetLambda`, `NeedsOpenLambda`, `NeedsPatchLambda`, `NeedsReceiptLambda`, `NeedsService`, `NeedsQueryService`, `NeedsOpenQueryService`, `NeedsKeys`, `NeedLine`, `PostNeedsCommand`, `UpdateNeedCommand`.
  - `services/inventory/` — `InventoryLambda`, `InventoryService`, `InventoryKeys`, `BundleLine`, `CreateBundleCommand`, `AdjustBundleCommand`.
  - `services/runs/` — `ClaimLambda`, `ClaimService`, `ConflictMapper`, `PickupLambda`, `PickupService`, `DeliveryLambda`, `DeliveryService`, `RedirectLambda`, `RedirectService`, `ReleaseLambda`, `ReleaseService`, `ExpireLambda`, `ExpireService`, `EventBridgeLeaseScheduler`, `NoopLeaseScheduler`, `ProjectionLambda`, `ProjectionHandler`, `RunsProjector`, `ReconciliationLambda`, `ReconciliationService`, `RunGetLambda`, `RunQueryService`, `RunsMineLambda`, `RunsMineQueryService`, `RunsActiveLambda`, `RunsActiveQueryService`, `BundleBoardLambda`, `BundleBoardQueryService`, `Handlers`, `RunsKeys` + `Simulator` (`sim/Simulator.java`).
  - `services/ai-intake/` — `intake.py` (`strip_pii`, `apply_guardrails`, `parse`, `bedrock_model`, `handler`).
  - `services/matching/` — `scorer.py`, `matching.py`, `explain.py` (pure Python deterministic ranking & redirect evaluation).
  - `services/forecast/` — `heuristic.py`, `regression.py`, `weather.py`, `forecast.py` (nightly Open-Meteo + `cold_night_card`).
  - `services/notification/` — `routing.py`, `throttle.py`, `app.py` (AppSync SigV4 publish + G7 throttle stub).
  - `services/stream-publisher/` — `app.py` (DynamoDB Stream → EventBridge envelope).
- **`web/` (React 18 + Vite 5 + TypeScript):**
  - `web/src/main.tsx`, `config.ts`, `amplify.ts`, `session.ts`, `api.ts`, `App.tsx`, `Login.tsx`, `Dashboard.tsx`, `AdminPanel.tsx`, `ShelterPanel.tsx`, `LeadPanel.tsx`, `VolunteerPanel.tsx`, `ui.tsx`, `styles.css`.
  - `web/src/offline/` — `db.ts`, `outbox.ts`, `outbox.test.ts`, `test-setup.ts`.
- **`analytics/athena/`:** `00-create-table.sql`, `wvwd.sql`, `fairness.sql`.
- **`scripts/` & CI:** `cloudshell-deploy.sh`, `deploy.sh`, `create-org.sh`, `seed-demo.sh`, `backfill-open-needs.sh`, `teardown.sh`, `gen-user-guide-docx.py`, `.github/workflows/ci.yml`, `amplify.yml`.

---

## 9. Original PRD vs. Current Implementation (`e3486ad`) Traceability Matrix

### 9.1 Features (`F1`–`F19` from PRD §12.1)

| PRD ID | Feature | MoSCoW | Implementation Status at `e3486ad` | Notes |
|---|---|---|---|---|
| **F1** | Atomic bundle claim + lease expiry | Must | **Implemented & Deployed** | `ClaimService` 4-op `TransactWriteItems` + `EventBridgeLeaseScheduler` + `ExpireLambda` + 5-min `ReconciliationLambda`. |
| **F2** | Collection point stock & bundle intake | Must | **Partially Implemented** | `POST /bundles` (`InventoryLambda`) works. `voidBundle`/`adjustBundle`/`getStock` exist in `InventoryService` only (no HTTP routes); `OnRunPickedUp` event consumer & `STOCK#` counters not wired. |
| **F3** | Shelter need board (post, update, receive) | Must | **Implemented** | `POST /needs`, `GET /needs`, `GET /needs/open`, `PATCH /needs/{id}` (cancel), `POST /needs/{id}/receipts` + auto-`FULFILLED` + 4 PM IST `TONIGHT` cutoff + SLA badges. `updateNeed` (changing qty) has no HTTP route; `confirmReceipt` lacks `NeedReceived` outbox. |
| **F4** | Volunteer run list (nearby, ranked, rule-based) | Must | **Partially Implemented** | Open needs sorted by `urgency + age` (`GSI1`) and available bundles (`GSI3`) are live in `VolunteerPanel`. Geohash proximity & `matching/scorer.py` ranking are not yet wired to `/match/suggestions`. |
| **F5** | Pickup & delivery confirmation (code/QR + photo) | Must | **Partially Implemented** | Lead pickup (`POST /runs/{id}/pickup`) and volunteer delivery (`POST /runs/{id}/delivery`) work. 4-digit `PickupCode` return/verification and S3 delivery photo upload are deferred. |
| **F6** | Mid-route need-change alert + redirect | Must | **Partially Implemented** | Volunteer-initiated `POST /runs/{id}/redirect` works end-to-end (`PICKED_UP → REDIRECTED`). Automatic `NeedChanged → RunNeedsAttention → RedirectSuggested → AppSync WebSocket` alert & split redirect are deferred. |
| **F7** | Offline run mode (cache + outbox) | Should | **Code Module Only** | `web/src/offline/db.ts` & `outbox.ts` implement Dexie outbox + pull-first `flush()`, but `vite-plugin-pwa`, `dexie`, and `VolunteerPanel` wiring are not integrated into the deployed SPA yet. |
| **F8** | AI free-text need parsing (Hindi/Hinglish/English) | Should | **Partially Implemented** | `IntakeFn` deployed in `JobsStack` and pure `strip_pii`/`apply_guardrails` unit-tested, **but** no `/intake/parse` API route, no `SYSTEM` prompt in `bedrock_model`, missing `audience`/`notes`/`IntakeTable`/`aiTrace`/`evals`. |
| **F9** | AI run suggestions with explanation | Should | **Pure Python Only** | `scorer.py`, `matching.py`, `explain.py` unit-tested; no Lambda/API route or Bedrock explanation wired. |
| **F10** | Cold-night demand forecast (weather-based) | Could | **Backend Job Deployed** | `ForecastFn` scheduled nightly (15:30 UTC) writing to `ForecastTable`; no API route or `AdminPanel` forecast card yet. |
| **F11** | Coordinator live ops board | Should | **Partially Implemented** | `Dashboard.tsx` & `GET /runs/active` & `AdminPanel` show live stats via manual Refresh; no AppSync WebSocket live push or consolidated `/board` endpoint. |
| **F12** | Volunteer onboarding & approval | Must | **Implemented (Upgraded)** | Replaced self-signup + approval queue with Admin-provisioned onboarding in `AdminPanel` / `AdminLambda`, separate MFA-required `AdminAuthStack`, one-time temp passwords, and opt-in SES email invites. |
| **F13** | Impact report export (CSV/PDF) | Could | **Deferred** (Athena SQL `wvwd.sql`/`fairness.sql` written; UI export absent). |
| **F14–F19** | WhatsApp bot, Voice notes, Photo count, Route opt, Donor page, Multi-org board | Won't / Ph. 2–3 | **Deferred as planned**. |

### 9.2 User Stories (`US-01`–`US-42`), Guardrails (`G1`–`G17`), and Security (`K6`–`K8`)

- **Onboarding (`US-01`–`US-03`):** Implemented via admin-initiated Cognito provisioning (`AdminLambda`), role groups, `Auth.requireApproved`, `custom:shelterId` object binding, and dual-pool mandatory Admin MFA. Self-signup is disabled in `AdminPool` and un-surfaced in `Login.tsx`; `DELETE /me` (DPDP erasure) is not built yet.
- **Supply & Needs (`US-10`–`US-23`):** `US-10`, `US-20`, `US-23`, and cancel (`US-22`) work in UI+API; bundle void/adjust UI (`US-12`), stock-by-item view (`US-11`), AI free-text UI (`US-21`), and automatic mid-route re-evaluation on `NeedChanged` (`US-22`) remain pending.
- **Runs & Claims (`US-30`–`US-36`):** Atomic claim (`US-31`), auto-expiry (`US-32`), release (`US-33`), lead pickup (`US-34`), and manual redirect (`US-35`) are live. T-15m warning + `POST /runs/{id}/extend` (`US-32`), 4-digit pickup code verification (`US-34`), split redirect (`US-35`), and offline UI sync (`US-36`) remain pending.
- **Guardrails (`G1`–`G17`):**
  - *Active in Runtime/Infra:* `G1` (`ReconciliationLambda` + `IntegrityViolation` EMF + `G1IntegrityAlarm`), `G3` (`ReconciliationService` negative checks), `G7` (`throttle.py` pure rule), `G11` (`intake.py` fail-closed evidence & 3x headcount cap), `G13` (`G13ClaimLatencyAlarm`), `G14` (`G14ErrorRateAlarm`), `G16` (5-min recon + DLQ alarms).
  - *SQL / Offline / Deferred:* `G4` (`fairness.sql`), `WVWD` (`wvwd.sql`), `G2` (spot check), `G5`, `G6` (driver outcome tap), `G8` (night safety rule), `G10`, `G12`/`G17` (AWS Budgets manual), `G15` (client telemetry).
- **Ethics & Privacy (`K6`, `K7`, `K8`):** Zero beneficiary PII is stored anywhere. `AdminService` stamps `addressVisibility: "CLAIM_ONLY"` on shelters, though shelter addresses/phone numbers are not stored or gated on `/needs/open` yet.

---

## 10. Known Gaps, Discrepancies & Recommended Rectifications

1. **CI / Web `package.json` Mismatch (Immediate Fix):**
   - `.github/workflows/ci.yml` runs `cd web && npm ci && npm run test && npm run build`, **but** `web/package.json` at `e3486ad` has **no `"test"` script** and omits `dexie`, `vitest`, `fake-indexeddb`, and `vite-plugin-pwa` (even though `web/src/offline/db.ts`, `outbox.ts`, and `outbox.test.ts` import `dexie` and `vitest`). Restore `vitest` / `dexie` / `"test": "vitest run"` or remove dead test refs from CI.
2. **Python Lambda Packaging for Third-Party Dependencies:**
   - `events-stack.ts` and `forecast-service.ts` / `intake-service.ts` / `notification-service.ts` pass `Code.fromAsset('services/<svc>')` directly without bundling `requirements.txt` (meaning `pywebpush` in `services/notification/requirements.txt` is not packaged into the deployment artifact).
3. **`AI Intake`, `Matching`, `Notification`, and `Forecast` Runtime Completion:**
   - Add `SYSTEM` prompt, `audience`, `notes`, `IntakeTable` write, `aiTrace`, SSM `MODEL_ID`, and `evals/cases.jsonl` to `services/ai-intake/intake.py`, and wire `POST /intake/parse`.
   - Wire `AppSync Events` (`EventApi` + `onSubscribe` auth) and `NOTIF_TABLE` rate persistence in `services/notification/app.py`.
   - Wire `Matching` Lambda (`GET /match/suggestions` + `RunNeedsAttention -> RedirectSuggested`) and `GET /forecast` + `GET /board` admin endpoints.
4. **Outbox & Analytics Completion:**
   - Fix `InventoryService.voidBundle`/`adjustBundle` and `NeedsService.updateNeed`/`cancelNeed` writing `null` `orgId`/`itemType` inside nested `lastEventData` (top-level `detail.orgId` is populated by `stream-publisher`).
   - Add per-event `eventId` outbox emission (`NeedReceived`) in `NeedsService.confirmReceipt` (and per-run attribution or `ReconciliationService` check for `pledged == sum(active runs)`), then wire **EventBridge → Firehose → S3 Parquet** so `analytics/athena/wvwd.sql` and `fairness.sql` execute against live events.
5. **Remaining MVP Product Features:**
   - Return & verify 4-digit `PickupCode` with attempt lockout (`US-34`).
   - Implement `ExtendService` (`POST /runs/{runId}/extend`), `ReturnService` (`RETURNED` state), and split/partial redirect (`qtyMin < runQty`).
   - Wire `web/src/offline/outbox.ts` + `vite-plugin-pwa` into `VolunteerPanel.tsx` for real offline delivery confirmation, and add `K7` women's shelter address gating + `K8` phone masking when address/phone fields are added.
