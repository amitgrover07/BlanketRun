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

## 2. Signing in

Open the app URL (the CloudFront link printed by the deploy). Sign in with the email and
password for your role. Demo accounts created by `scripts/seed-demo.sh`:

| Role      | Email                        | Sees                                           |
|-----------|------------------------------|------------------------------------------------|
| Shelter   | `shelter-test@example.com`   | Post needs, track its own needs                |
| Lead      | `lead-test@example.com`      | Org-wide open needs, register supply bundles   |
| Volunteer | `volunteer-test@example.com` | Open needs, available bundles, claim + deliver |

The header always shows **who you are**, your **role**, and your **org**, with a **Sign out**
button on the right. Every signed-in user lands on a **Dashboard** with summary tiles, then
their role panel below.

> Your account must be **APPROVED** (an admin attribute). If it isn't, a banner warns you and
> most actions will be rejected.

---

## 3. Shelter - post and track needs

![Shelter screen](images/ui-shelter.png)

**Dashboard tiles**

- **Needs posted** - every need this shelter has created.
- **Still open** - needs not yet cancelled.
- **Open · tonight** - open needs with urgency `TONIGHT` (shown in red - these are the priority).
- **Units received** - total items delivered against this shelter's needs so far.

**Post a need** (left card)

1. Choose an **Item type** (BLANKET, JACKET, SWEATER, ...).
2. Enter a **Size** (e.g. ADULT), a **Quantity requested**, and an **Urgency**
   (TONIGHT / 48H / WEEK).
3. Click **Post need**. A green confirmation shows the new need id.

**Your needs** (table)

A live table of this shelter's needs, **sorted by urgency then oldest-first**, with a colour
**urgency badge** and a **status** pill. Each open need has inline **Actions**:

- **Receive** - type the quantity that arrived and click Receive. "Recv" and the dashboard
  "Units received" go up. Do this each time a delivery lands.
- **Cancel** - removes the need from every board (yours and the org-wide board).

Click **Refresh** to pull the latest.

---

## 4. Lead - match demand to supply

![Lead screen](images/ui-lead.png)

**Dashboard tiles**: open needs across the org, how many are needed tonight, available
bundles, and total units on offer.

**Step 1 - Pick an open need to supply** (full-width table)

Every open need in your org, **sorted by urgency then oldest-first**, with a radio indicator
per row. **Click a row** and the bundle form below is pre-filled with that need's item type,
size, and quantity - no retyping. Urgency badges make `TONIGHT` needs obvious.

**Step 2 - Register a supply bundle** (left card)

1. If you clicked a need, item / size / quantity are already set (a hint shows which need);
   otherwise set them yourself. Adjust the **Collection point id** and **Quantity** as needed.
2. Click **Create bundle**. It appears on the volunteer board within a few seconds.

**Confirm pickup** (right card)

When a volunteer has claimed a run and collected the items, paste the **run id** and click
**Confirm pickup** to move the run from `CLAIMED` to `PICKED_UP`.

---

## 5. Volunteer - claim and deliver (click, don't copy)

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

- **Mark delivered** - complete the delivery (enabled for CLAIMED / PICKED_UP / REDIRECTED).
- **Release** - give up the claim so someone else can take it.

(The lead confirms **pickup** between claim and delivery - see section 4.)

---

## 6. Try the whole journey in 2 minutes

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

## 7. Troubleshooting

| Symptom | Cause / fix |
|---|---|
| A new bundle isn't on the volunteer board | Projection lag. Wait a few seconds, click **Refresh**. |
| "Account status is ... not APPROVED" banner | An admin must set your `status` to APPROVED. |
| Shelter dashboard shows more open needs than the lead/volunteer board | Needs posted **before** the org-board index shipped lack its keys. Run `scripts/backfill-open-needs.sh` once; all new needs are fine automatically. |
| Lists look empty right after a post | Click **Refresh**; the read models are eventually consistent. |

---

*Screenshots are illustrative; wording such as the volunteer step labels reflects the current
build and may differ slightly from older captures.*
