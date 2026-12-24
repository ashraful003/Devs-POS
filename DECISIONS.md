# Decisions (D1-D6) and checkpoints (C1-C4)

Every claim below names the test that proves it. Run them all with `./gradlew test`.
Numbers quoted here are printed by `./gradlew :domain:printAnswers` (see [ANSWERS.md](ANSWERS.md)).

---

## C1 - Why `Double` is risky for 1,094.31 BDT, and VAT 47.025 by hand

**Why not Double.** A `Double` stores a binary fraction. 1094.31 has no exact binary form; the nearest `Double` is

```
1094.31  ->  1094.3099999999999454303178936243057250976562...
47.025   ->    47.0249999999999985789145284797996282577514...
```

The stored values are *slightly below* what was typed. Two things go wrong:

1. **Half-up rounding sees the wrong side of the tie.** 47.025 is exactly half-way between 47.02 and 47.03. In `Double`
   it is a hair *under* the tie, so `BigDecimal(47.025).setScale(2, HALF_UP)` gives **47.02** instead of **47.03**.
   One poisha wrong, on the very VAT line that the acceptance test checks.
2. **Errors add up.** `0.1 + 0.2 = 0.30000000000000004`. A sum of many line totals, discounts and VAT drifts, and
   `==` on money stops being reliable (`0.1 + 0.2 == 0.3` is `false`, and the same kind of error hides in a 2-decimal total).

**How the engine avoids it.** All money is `Long` poisha, percentages are basis points (5% = 500 bps), and a percentage
step is computed in integers: `Money.percentOf(amount, bps) = divRoundHalfUp(amount * bps, 10_000)`. No fraction ever
exists, so there is nothing to be "a hair under".

**VAT 47.025 by hand** (the VAT line of order O3; discounted subtotal 940.50 BDT):

```
discounted subtotal = 940.50 BDT = 94,050 poisha
VAT = 94,050 x 500 / 10,000 = 4,702.5 poisha          <- exactly half a poisha
half-up: .5 rounds UP                                  -> 4,703 poisha = 47.03 BDT
total before rounding = 940.50 + 47.03 = 987.53 BDT
payable: 987.53 -> .53 is >= .50 -> rounds UP          -> 988 BDT
```

(The brief's example "47.025 BDT" is the same idea one decimal deeper: 47.025 BDT is 4,702.5 poisha.)
Test: `PricingTest` -> `VAT 47_025 rounds half-up to 47_03...`, `half-up edge cases in integer arithmetic`,
`a double cannot hold 1094_31 or 47_025 exactly - why money is Long poisha` (it prints the `BigDecimal` of the `Double`).

---

## C2 - The card wrapper under each callback pattern

Code: [CardGateway.kt](domain/src/main/kotlin/com/devsstream/pos/domain/payment/CardGateway.kt). The wrapper calls
`terminal.charge()` **exactly once** per ref, then waits on a `CompletableDeferred` for at most 15 s.
Every result is also pushed to a *sink* that writes it to the database, independently of the waiting coroutine.

| Case | What happens | Test |
|---|---|---|
| (a) callback once | The deferred completes, `charge()` returns `Approved`/`Declined`; the sink persists it. | `C2a` |
| (b) callback twice | `complete()` on a finished deferred is a no-op, so the wrapper returns the first answer. The sink receives both, but the database transition is guarded (only `CHARGING`/`UNKNOWN` can become `APPROVED`), so the second changes nothing: one payment, one order. | `C2b`, `TC-13`, `the same approval delivered 50 times concurrently...` |
| (c) callback never | After 15 s the wrapper calls `queryStatus(ref)` **before anything else**: `APPROVED` -> Approved, `DECLINED` -> Declined, `NOT_FOUND` -> `Unknown` (tender becomes `UNKNOWN`, the cashier decides). `charge()` is never called again. | `C2c`, `C2c2`, `TC-12` (real 15 s wait; `attempts(ref) == 1`) |
| (d) callback after the coroutine was cancelled | The terminal thread still calls our callback; it completes a deferred nobody awaits (harmless) and calls the sink, which writes the result in the app scope. On cancellation the service also asks `queryStatus` once and records the answer. Nothing is lost, nothing is charged again. | `C2d`, `TC-17 the screen and its scope disappear...` |

A late approval after the cashier already said "NOT charged" is never silently dropped: the tender keeps `VOIDED`
but gets a `CONFLICT: late APPROVED` note, so the evidence exists.

---

## C3 - POST reached the server, the app was killed before the response

State at the moment of the kill: the order is in Room as `SYNCING` (it was claimed before the call), `syncAttempts`
has not been incremented, `serverOrderNo` is empty. The server *has* the order.

Next launch, step by step ([AppContainer.start](app/src/main/kotlin/com/devsstream/pos/AppContainer.kt)):

1. `SyncEngine.requeueInterrupted()` finds every order left in `SYNCING` and puts it back to `PENDING`
   (no attempt is counted: we do not know that it failed).
2. `SyncScheduler.kick()` enqueues the unique `order-sync` work (WorkManager also re-runs pending work by itself,
   and a 15-minute periodic worker is a safety net).
3. `SyncWorker` -> `SyncEngine.runPending()` takes the oldest `PENDING` order, i.e. the same order first
   (creation order is kept), and POSTs the **same stored JSON** with the **same `clientOrderId`**.
4. The fake API looks the id up (unique index in its own database) and answers with the **same** `serverOrderNo`
   and `duplicate = true`. It does not create a second order.
5. The app treats `duplicate = true` as success: status `SYNCED`, `serverOrderNo` stored, `serverDuplicate = true` shown.
6. The queue continues with the orders behind it.

The same path handles "server saved it, then answered HTTP 500": that counts as one failed attempt, the retry gets
`duplicate = true`. Tests: `TC-15`, `an HTTP 500 after the server saved counts as a failed attempt...`,
`RoomLayerTest` (SYNCING requeue on a real database), `AppWiringTest` (real worker).

---

## C4 - The phone says 19 November and the app is offline: which day is the sale?

**20 November** (the business day of the *server's* clock). The app never reads the phone's calendar to decide the day.
Server time is `serverAnchor + (monotonic counter now - monotonic counter at anchor)`. The monotonic counter
(`SystemClock.elapsedRealtime`) is not affected by the user changing the date or time, so the phone's 19 November
simply does not matter. The business date is taken from that server time converted to the catalog's time zone
(`Asia/Dhaka`) and **locked into the order at checkout**, together with the prices.
Tests: `TC-09 phone clock says 19 Nov 09-00 and the app is offline - the sale is priced and filed on 20 Nov`,
`server time follows the monotonic counter and ignores the phone clock`.

---

## D1 - Server time, offline, and after a restart

* **Learning it.** Every response of the fake API carries `serverTime`. The app records
  `(serverMs, elapsedRealtime at the midpoint of the request, boot id, wall clock)` as an anchor. Using the midpoint of
  send and receive splits the network latency in half (test: `the anchor sits at the midpoint of the request...`).
* **Offline.** `now = serverMs + (elapsedRealtime - anchorElapsed)`. It keeps running with no network and ignores edits of
  the phone's date.
* **After a process restart.** The anchor is persisted (`SharedPreferences`, written with `commit()`) and re-read,
  and `elapsedRealtime` is still valid in the same boot (test: `server time survives a process restart...`).
* **After a reboot.** `elapsedRealtime` restarts from zero, so the anchor is unusable. The clock bridges *once* using the
  wall-clock difference since the last 60-second checkpoint (never negative, so time cannot go backwards), re-anchors on the new boot and
  flags itself `ESTIMATED` until the next server response corrects it (tests: `after a reboot...`,
  `a clock set backwards before a reboot cannot move server time backwards`).
* **The remaining hole, stated honestly.** If the app has *never* heard from the server (fresh install, no network), there is
  no anchor and **a sale cannot start** (`ServerTimeUnavailableException`; the header says "server time unknown").
  I chose refusing over silently falling back to the phone's clock, because the spec says the cashier can change it.
  Test: `a sale cannot start while the server time is unknown`.
* The price, the happy-hour window, the coupon expiry and the business day are all decided from this clock *once*, at checkout.

## D2 - Order states and what the cashier sees

Three small state machines, each persisted.

**Checkout** (an order being paid): `OPEN -> COMPLETED` or `OPEN -> CANCELLED`.
*Cashier sees:* the checkout screen (amount, paid so far, still due, one row per payment). It is shown whenever an
`OPEN` checkout exists, also after rotation or a restart. Cancel is refused while money is held.

**Payment (tender):**

```
cash : RECEIVED ──(cashier hands it back, only before the sale is saved)──► VOIDED
card : CHARGING ──approved──► APPROVED
                 ├─declined─► DECLINED          (another tender, with a NEW card ref, may follow)
                 └─no answer, status query cannot tell─► UNKNOWN ──re-check──► APPROVED | DECLINED
                                                           ├─cashier: "customer WAS charged"──► APPROVED
                                                           └─cashier: "NOT charged"──────────► VOIDED
```

*Cashier sees:* "Waiting for the card terminal..." (`CHARGING`), a red decline reason (`DECLINED`), or an `UNKNOWN`
panel with *Ask terminal again / Customer WAS charged / NOT charged*. `UNKNOWN` is never charged again automatically.

**Order** (a saved sale):

```
PENDING ──worker claims it──► SYNCING ──200 or duplicate──► SYNCED
   ▲                              │
   │  app killed / worker stopped │ failure, attempts+1 < 5
   ├──────────────────────────────┤
   │                              └─ attempts = 5 ──► FAILED ──Retry (attempts reset)──► PENDING
```

*Cashier sees:* the receipt number and a status label per order in the Orders tab, the attempt count and last error, a
**Retry** button on `FAILED`, and `to upload: N` in the header. `SYNCING -> PENDING` is not a failure and does not add an attempt.
A `FAILED` order does not block the ones behind it; an order that has failed fewer than 5 times *does* hold the line,
so creation order is preserved.

## D3 - When the client id and the card ref are created

Order of events when the cashier presses *Checkout*, then *Charge card*:

1. **Checkout:** one transaction writes the checkout row with the **client order id** (a UUID) and the locked price.
   This happens before any card is touched.
2. **Charge card:** one transaction writes a tender row `CHARGING` containing a **fresh card ref** (a UUID per attempt).
   The transaction commits.
3. *Only then* `terminal.charge(amount, ref, ...)` is called, once, in the application scope.

So at the moment `charge()` runs, both ids are already on disk. If the process dies one instruction later, recovery finds
the ref in the database and asks `queryStatus(ref)`; it never has to invent a new ref for money that may be taken.
A new ref is created only for a *new* attempt after a decline or after the cashier confirmed "NOT charged".
Test: `D3 the card ref is already in the database as CHARGING at the moment charge is called`.

## D4 - Split payment order, and a decline after cash was taken

* Either tender can come first; the cashier chooses. The screen offers *Cash part* (an amount less than due) and *Charge card*
  (amount defaults to what is still due). Only one card payment can be in flight at a time, and a tender cannot exceed what is due.
* The order is saved **only when the approved/received tenders cover the payable** and no card is in flight.
* **Cash first, then the card is declined:** the cash tender stays `RECEIVED`, the card tender becomes `DECLINED`, the checkout
  stays `OPEN` and shows "Still due". Nothing is lost. The cashier can take the remainder in cash, or try another card
  (new ref), or hand the cash back (`VOIDED`) and cancel. Test: `D4 cash taken first then the card is declined...`.
* **Card first, then cash:** TC-10 (card 600 approved, cash 500 tendered for the 494 still due, change 6).

## D5 - The catalog changes while 3 orders are unsynced

**The prices that were charged are the prices that are sent and printed.** At checkout the full `PriceBreakdown`
(lines, unit prices, promos, discount, VAT, payable, catalog version) is frozen into the checkout, and when the order is
saved the upload JSON is built once and stored as text (`payloadJson`). The sync worker posts that text. It never re-prices
from the current catalog, and receipts and the order detail screen render the stored breakdown.
The new catalog only affects *new* sales (the cart is re-priced live; a checkout already in progress keeps its price).
Test: `D5 catalog changes while 3 orders are unsynced - the old prices are sent and printed`.

## D6 - Room schema and JSON shape

Database `pos.db` (schema exported to [app/schemas](app/schemas/com.devsstream.pos.data.db.PosDatabase/1.json)):

| Table | Purpose | Key constraints |
|---|---|---|
| `checkouts` | one row per sale in progress/finished; locked price + `breakdownJson` | status, `clientOrderId` unique |
| `tenders` | every cash/card attempt: method, state, amount, tendered, change, `cardRef`, authCode, note | `cardRef` unique; FK to checkout |
| `orders` | the saved sale: receipt no., business date, payable, status, attempts, `lastError`, `serverOrderNo`, `payloadJson` | `clientOrderId` unique, `receiptNo` unique, `(businessDate, receiptSeq)` unique |
| `order_lines` | one row per cart line with unit price, line total, free units, name snapshot | FK to order (no cascade: orders are never deleted) |
| `payments` | the approved tenders that paid the order (method, amount, tendered, change, ref) | FK to order |
| `catalog_cache` | last catalog JSON + version, so the app starts offline | |

Order + lines + payments + the checkout's `COMPLETED` are written in **one** `withTransaction`. The unique indices make it
impossible to store a second order for one client id or to reuse a receipt number, even by a bug.
The index on `orders(status)` serves the sync queue and the unsynced count; the unique `(businessDate, receiptSeq)` index
also serves the per-day summary query.
The fake server keeps its own database (`fake_server.db`) with a unique `clientOrderId`, so it is idempotent across restarts.

**The JSON that is stored and POSTed** (money in poisha; this is the real output for Appendix B order O3, a card + cash split
with a coupon):

```json
{
  "schemaVersion": 1,
  "clientOrderId": "seed-2026-11-20-O3",
  "receiptNo": "T1-20261120-0003",
  "terminalId": "T1",
  "businessDate": "2026-11-20",
  "createdAtServerMs": 1795172340000,
  "createdAt": "2026-11-20T16:59:00+06:00",
  "catalogVersion": 1,
  "couponCode": "DEVS10",
  "breakdown": {
    "lines": [
      { "productId": "iced-tea", "productName": "Iced Tea", "category": "BEVERAGE", "sizeId": "large", "sizeName": "Large",
        "options": [], "quantity": 3, "unitPrice": 15000, "lineTotal": 45000, "freeUnits": 0, "bundleDiscount": 0, "timedDiscount": 4500 },
      { "productId": "chicken-sandwich", "productName": "Chicken Sandwich", "category": "FOOD", "sizeId": null, "sizeName": null,
        "options": [], "quantity": 2, "unitPrice": 32000, "lineTotal": 64000, "freeUnits": 0, "bundleDiscount": 0, "timedDiscount": 0 }
    ],
    "grossTotal": 109000,
    "promos": [ { "id": "P2", "name": "Happy hour", "step": "TIMED", "amount": 4500, "note": "15:00:00-17:00:00" } ],
    "subtotal": 104500,
    "candidates": [ { "id": "T1", "amount": 8000, "eligible": true }, { "id": "C1", "amount": 10450, "eligible": true } ],
    "appliedDiscountId": "C1",
    "orderDiscount": 10450,
    "discountedSubtotal": 94050,
    "vatRateBps": 500,
    "vat": 4703,
    "totalExact": 98753,
    "payable": 98800,
    "roundingAdjustment": 47
  },
  "payments": [
    { "method": "CARD", "amount": 50000, "cardRef": "seed-O3-card-1", "authCode": "SEED" },
    { "method": "CASH", "amount": 48800, "tendered": 48800, "change": 0 }
  ]
}
```

(Shortened for reading: the real payload also carries the remaining breakdown fields such as `pricedAtEpochMs`,
`couponStatus`, `vatName`, and `null` fields. The complete text is printed by `./gradlew :domain:printAnswers`.)

Choices behind the shape: money is always integer poisha (never a decimal string); the breakdown is embedded so the server
can audit every step; `schemaVersion` allows evolution; `clientOrderId` is the idempotency key; `createdAtServerMs` is
server time, not device time.
