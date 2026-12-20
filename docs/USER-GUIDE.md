# Blanket Run - User Guide

Warm-item (blanket / jacket) donation logistics for Delhi. This guide walks the full
end-to-end journey across the three roles - **Shelter**, **Lead**, and **Volunteer** - and
explains every screen in the web app.

> Audience: shelter staff, area leads, and volunteers using the app, plus the operator who
> seeds demo accounts. No technical background assumed.

---

## 1. The big picture

A warm item moves through the platform in four steps:

1. **A shelter posts a need** - "SH1 needs 10 adult blankets, tonight."
2. **A lead registers a supply bundle** at a collection point - "20 blankets ready at POINT1."
3. **A volunteer claims** a bundle against a need - the system picks a single winner and
   hands the volunteer a short-lived *lease* (their reservation) to go collect and deliver.
4. **Pickup and delivery** are confirmed, and the need's received count goes up.

Everything is **tenant-scoped**: you only ever see needs, bundles, and dashboards for your
own organisation (shown as `org ORG1` in the header) and city.

The platform is event-driven. After a write (a new bundle, a claim), a background projection
updates the read models, so a new bundle can take **a few seconds** to appear on the
volunteer board. If you don't see something immediately, click **Refresh**.

---

## 1a. Roles and organisations

### The four roles

| Role | Who they are | What they can do | Key scoping |
|------|--------------|------------------|-------------|
| **SHELTER** | Staff at a relief shelter | Post needs for their shelter, record receipts, cancel needs | Bound to **one shelter** (`custom:shelterId`); can only act on that shelter's needs |
| **LEAD** | An org coordinator | See all open needs across the org, register supply bundles at collection points, confirm pickups | Sees the whole **org**, not tied to one shelter |
| **VOLUNTEER** | A field volunteer | See open needs + available bundles, claim a bundle (gets a short lease), confirm pickup/delivery, redirect | Limited by **max concurrent claims**; org-scoped |
| **ADMIN** | Org administrator | Provision the org: create shelters, collection points, and users (any role); approve/scope them | Lives in a **separate MFA-required pool**; pinned to one org |

Every role except ADMIN lives in the main user pool with **MFA optional**. ADMINs live in a
**separate pool with MFA required** (they can create users and grant roles, so their sessions must
always be second-factor authenticated). A user's role is a Cognito **group** on their token; their
tenant and approval are Cognito attributes (`custom:orgId`, `custom:cityId`, `custom:status`,
and for a shelter user `custom:shelterId`) that **only an admin flow can set** - a user can never
set their own.

### What an "organisation" (org) is

An **org** is a **tenant** - one NGO / relief operator. It is not a record you manage in a table;
it is an **id** (e.g. `ORG1`) carried as `custom:orgId` on every user, and stamped onto every
shelter, collection point, need, bundle and run that org creates. All reads and writes are filtered
by it, which is the platform's isolation guarantee: **one org can never see or touch another org's
data.** A **city** (`custom:cityId`, e.g. `DEL`) scopes the org-wide open-needs board within an org.

Because an admin's `orgId` comes from **their own token**, everything they create in the console
(shelters, points, users - including new admins) automatically inherits **their** org. That is why
the console has no "choose org" field: an admin only ever operates inside their own org.

### Creating a new org

Since a tenant admin is pinned to their own org, they **cannot** (and should not) create other orgs
from the UI - that would mint tenants they can't govern and weaken isolation. Creating a new org is a
**platform-operator** action: stand up the new org's **first admin**, who then self-provisions the
rest of that org from the console. Run this once per new org in CloudShell (from the repo root, after
a deploy):

```bash
ORG_ID=ORG_DELHI CITY=DEL ADMIN_EMAIL=admin@ngo.org bash scripts/create-org.sh
```

It creates that admin in the admin pool (ADMIN group, MFA required, `custom:orgId=ORG_DELHI`,
APPROVED) with a one-time password printed to you - **hand it over securely; it is not emailed**. The
new admin signs in, sets a password, sets up an authenticator app, then provisions their org's
shelters, collection points and staff - all automatically scoped to `ORG_DELHI`.

---

## 2. Signing in

Open the app URL (the CloudFront link printed by the deploy). Sign in with the email and
password for your role. Demo accounts created by `scripts/seed-demo.sh`:

| Role      | Email                        | Sees                                              |
|-----------|------------------------------|---------------------------------------------------|
| Admin     | `admin-test@example.com`     | Admin console (use **Admin sign-in**, MFA required) |
| Shelter   | `shelter-test@example.com`   | Post needs, track its own needs                   |
| Lead      | `lead-test@example.com`      | Org-wide open needs, register supply bundles      |
| Volunteer | `volunteer-test@example.com` | Open needs, available bundles, claim + deliver    |

The header always shows **who you are**, your **role**, and your **org**, with a **Sign out**
button on the right. Every signed-in user lands on a **Dashboard** with summary tiles, then
their role panel below.

> Your account must be **APPROVED** (an admin attribute). If it isn't, a banner warns you and
> most actions will be rejected.

**First sign-in with a temporary password.** Volunteers, leads and shelter users created in the Admin
console are **emailed an invitation** with their username and a one-time **temporary** password. On
first sign-in the app asks you to **set a new password** before it lets you in - enter and confirm a
new one, and you are signed in. (If the email does not arrive, the admin can read out the same temporary
password shown once in the console at creation time.) **Admins** are not emailed - they receive their
temporary password out of band from the admin who created them (see section 4).

**Admins sign in separately, with mandatory MFA.** Administrators are in a **separate login** with
multi-factor authentication **required**. On the login screen click **Admin sign-in**, then enter
the admin email and password. Because MFA is required, the **first** admin sign-in walks you through
setting up an authenticator app inline (add the shown secret to the app, enter the 6-digit code);
**every** later admin sign-in asks for a fresh 6-digit code. There is no way to use the admin console
without the second factor - it is enforced at the identity layer, not by a toggle.

---

## 3. Admin - provision the organisation

![Admin console](images/ui-admin.png)

Use **Admin sign-in** (separate login, MFA required - see section 2) to reach the **Admin console**.
This is where you set up everything the other roles depend on - before a shelter can post or a lead
can bundle, those registry records must exist. Everything you create is pinned to **your own org and
city** (taken from your sign-in); you cannot touch another org's data.

**Dashboard tiles**: shelters, collection points, and people in your org.

**Add a shelter** - give a shelter id (e.g. `SH2`), a name, and a type (GENERAL / WOMEN /
FAMILY / CHILDREN / MEN). The shelter can now receive needs posted against it.

**Add a collection point** - give a point id (e.g. `POINT2`), a name, and a short point code.
Leads can now register bundles at that point.

**Add a person** - give an email, pick a **role** (VOLUNTEER / LEAD / SHELTER / ADMIN), and for
a SHELTER person bind them to a shelter id (only a shelter in **your own org** is accepted);
for a VOLUNTEER optionally set **max claims**.

- **VOLUNTEER / LEAD / SHELTER**: the person is **emailed an invitation** with their username and a
  one-time **temporary password** (valid 7 days); the console also shows that password once as a
  fallback - copy it only if the email does not reach them.
- **ADMIN**: the temporary password is **never emailed**. An emailed admin credential could be used
  to complete the first sign-in and enroll the attacker's own authenticator, bypassing MFA. Instead the
  console shows the admin password **once** (valid 1 day) - copy it and hand it over **securely, out of
  band** (in person or another trusted channel). The new admin is created in the admin login and must
  change the password **and** set up an authenticator app on first sign-in (section 2).

They sign in, are prompted to set their own password, and are already APPROVED in your org.

> **Security.** Admin accounts can create users and grant roles, so admin access is protected by
> **mandatory MFA enforced at the identity layer**: administrators live in a separate Cognito user
> pool with MFA set to REQUIRED, and the `/admin` API accepts only that pool's tokens. Cognito forces
> a second factor on **every** admin sign-in, including the first (it drives TOTP setup inline), so
> there is no password-only window in which admin privileges can be used. The main app pool has no
> admin role at all. Grant ADMIN only to people who need it.

---

## 4. Shelter - post and track needs

![Shelter screen](images/ui-shelter.png)

**Dashboard tiles**

- **Needs posted** - every need this shelter has created.
- **Still open** - needs not yet cancelled or fully met.
- **Open · tonight** - open needs with urgency `TONIGHT` (shown in red - these are the priority).
- **Overdue (SLA)** - open needs past their time window (see **Age / SLA** below) - chase these first.
- **Units received** - total items delivered against this shelter's needs so far.

**Post a need** (left card)

1. Choose an **Item type** (BLANKET, JACKET, SWEATER, ...).
2. Enter a **Size** (e.g. ADULT), a **Quantity requested**, and an **Urgency**
   (TONIGHT / 48H / WEEK). **TONIGHT** (due by midnight IST) is only selectable **before 4 PM IST**.
3. Click **Post need**. A green confirmation shows the new need id.

**Your needs** (table)

A live table of this shelter's needs, **sorted by urgency then oldest-first**, with a colour
**urgency badge**, a **Remaining** count, an **Age / SLA** warning, and a **status** pill. Each
open need has inline **Actions**:

- **Receive** - type the quantity that arrived and click Receive. "Recv" goes up and **Remaining**
  (`requested - received`) goes down. Record **each** delivery as it lands - receipts add up, so a
  need can be filled over several drops (a **partial** receipt keeps the need open and highlights how
  many items are still outstanding).
- **Cancel** - removes the need from every board (yours and the org-wide board).

**Remaining & auto-fulfilment.** The **Remaining** column shows how many items are still needed; while
some but not all have arrived it is highlighted ("N left"). When receipts **meet or exceed** the
requested quantity the need flips to **FULFILLED** automatically and drops off the org-wide open-needs
board, so leads and volunteers stop seeing an already-met need.

**Age / SLA warning.** Each open need has a deadline: **TONIGHT is due by midnight IST** (00:00) of the
day it was posted; **48H = 48h** and **WEEK = 7 days** from when it was posted. The badge counts down
("5h left"); it turns **amber** when the need is close to its deadline ("expiring"), and **red** once the
deadline has passed ("N over" - time surpassed), and the whole row is tinted. Use it to chase needs that
are running late.

> **TONIGHT cutoff.** Because a TONIGHT need is due by midnight IST, it can only be **posted before
> 4 PM IST** - after that the TONIGHT option is disabled (and the API rejects it) so no one promises a
> same-night delivery with too little time left; use **48H** instead.

Click **Refresh** to pull the latest.

---

## 5. Lead - match demand to supply

![Lead screen](images/ui-lead.png)

**Dashboard tiles**: open needs across the org, how many are needed tonight, how many are
**overdue (SLA)**, available bundles, and total units on offer.

**Step 1 - Pick an open need to supply** (full-width table)

Every open need in your org, **sorted by urgency then oldest-first**, with a radio indicator
per row. **Click a row** and the bundle form below is pre-filled with that need's item type,
size, and quantity - no retyping. Urgency badges make `TONIGHT` needs obvious; the **Age / SLA**
badge flags needs that are expiring (amber) or past their window (red), and the **Remaining** column
shows how many items a partially-filled need still needs. Fully met needs disappear from this board
automatically.

**Step 2 - Register a supply bundle** (left card)

1. If you clicked a need, item / size / quantity are already set (a hint shows which need);
   otherwise set them yourself. Adjust the **Collection point id** and **Quantity** as needed.
2. Click **Create bundle**. It appears on the volunteer board within a few seconds.

**Step 3 - Confirm pickup** (right card)

A live table of in-flight runs in your org (newest first), each with a coloured **state** pill
- no run id to copy. Click a `CLAIMED` run, then click **Confirm pickup** to move it to
`PICKED_UP` once the volunteer has collected the items. Click **Refresh** to pull the latest.

> Redirecting a run to a different need mid-route is a **volunteer** action (after pickup), not
> a lead action, so there is no Redirect button here.

---

## 6. Volunteer - claim and deliver (click, don't copy)

![Volunteer screen](images/ui-volunteer.png)

The volunteer flow is a guided **3-step** sequence - no ids to copy anywhere.

**Step 1 - Pick an open need.** The table lists open needs sorted by urgency then time. Click
a row; the radio dot fills in and the row highlights.

**Step 2 - Pick a supply bundle.** Click a bundle row the same way.

**Step 3 - Claim.** The card shows your selected need and bundle as chips. Optionally set
**Qty min** (0 = claim the whole bundle), then click **Claim**. The button stays disabled
with a hint until both a need and a bundle are selected.

On success you get a **run id** and a **lease** (your time-boxed reservation). Because claims
are single-winner, if two volunteers race for the same need, only one wins; the other sees a
rejection and can pick again.

**My runs** (bottom card)

A table of your own claims, newest first, each with a coloured **state** pill - no run id to
copy. Click a run to select it, then:

- **Mark delivered** - complete the delivery. Enabled only **after the lead confirms pickup**
  (state PICKED_UP or REDIRECTED); a still-CLAIMED run cannot be delivered yet.
- **Release** - give up the claim so someone else can take it.
- **Redirect** - only after the lead confirms pickup (state PICKED_UP). If plans change en route,
  click Redirect, pick a different open need from the dropdown, and confirm. The whole bundle moves to
  that need (partial redirect is not supported) and the run becomes REDIRECTED; you then deliver as
  usual.

(The lead confirms **pickup** between claim and delivery - see section 5.)

---

## 7. Try the whole journey in 2 minutes

1. **Shelter** signs in, posts a need (BLANKET / ADULT / 10 / TONIGHT). Dashboard "Still
   open" goes up.
2. **Lead** signs in, sees that need at the top of *Open needs across the org*, registers a
   bundle (POINT1 / BLANKET / ADULT / 20). Waits a few seconds.
3. **Volunteer** signs in, clicks the need (Step 1), clicks the new bundle (Step 2), clicks
   **Claim** (Step 3). Copies nothing. Gets a run id.
4. **Lead** confirms pickup with that run id.
5. **Volunteer** selects the run under **My runs** and clicks **Mark delivered**.
6. **Shelter** enters the delivered quantity on that need and clicks **Receive**; "Recv" and
   the "Units received" tile go up, closing the loop.

---

## 8. Troubleshooting

| Symptom | Cause / fix |
|---|---|
| A new bundle isn't on the volunteer board | Projection lag. Wait a few seconds, click **Refresh**. |
| "Account status is ... not APPROVED" banner | An admin must set your `status` to APPROVED. |
| Admin can't sign in from the normal login | Use **Admin sign-in** on the login screen - admins are a separate login. |
| Admin sign-in asks to set up an authenticator app | Expected on first admin sign-in - MFA is required. Add the secret to an authenticator app and enter the code; later sign-ins ask only for a code. |
| First sign-in asks for a new password | Expected - newly created accounts use a one-time temporary password; set your own to continue. |
| Shelter dashboard shows more open needs than the lead/volunteer board | Needs posted **before** the org-board index shipped lack its keys. Run `scripts/backfill-open-needs.sh` once; all new needs are fine automatically. |
| Lists look empty right after a post | Click **Refresh**; the read models are eventually consistent. |

---

*Screenshots are illustrative; wording such as the volunteer step labels reflects the current
build and may differ slightly from older captures.*
