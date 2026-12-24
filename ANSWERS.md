# Answers Q1-Q6

All numbers come from running the app's own code (the real pricing engine, the real seed loader, the real
`LegacyCardTerminal` wrapper). One command prints every answer below:

```bash
./gradlew :domain:printAnswers      # ~20 s: Q5 really waits 15 s
```

Each answer also has a test that fails if it changes; the command for that test is given under the answer.
(Windows: `gradlew.bat`. Money is shown in BDT; the code holds poisha.)

---

## Q1 - Payable of each Appendix B order, and the day's total

| Order | Server time | Gross | Promotions | Subtotal | Order discount | After discount | VAT 5% | Total before rounding | **Payable** |
|---|---|---:|---|---:|---|---:|---:|---:|---:|
| O1 | 08:40 | 330.00 | - | 330.00 | none | 330.00 | 16.50 | 346.50 | **347** |
| O2 | 15:10 | 1,020.00 | P1 -120.00, P2 -66.00 | 834.00 | none (below 1,000) | 834.00 | 41.70 | 875.70 | **876** |
| O3 | 16:59 | 1,090.00 | P2 -45.00 | 1,045.00 | C1 -104.50 (beats T1 80.00) | 940.50 | 47.03 | 987.53 | **988** |
| O4 | 17:00 | 1,355.00 | P1 -120.00 (no P2 at 17:00:00) | 1,235.00 | T1 -80.00 | 1,155.00 | 57.75 | 1,212.75 | **1,213** |
| O5 | 11:20 | 550.00 | - | 550.00 | C1 -55.00 | 495.00 | 24.75 | 519.75 | **520** |
| O6 | 15:45 | 1,260.00 | P1 -300.00, P2 -36.00 | 924.00 | none | 924.00 | 46.20 | 970.20 | **970** |

**Day total payable (20 Nov 2026): 4,914 BDT over 6 orders.**
(347 + 876 + 988 + 1,213 + 520 + 970 = 4,914.)

How each line item arises, so it can be checked by hand against Appendix A:

* O1: Americano Regular 180 + Croissant 150.
* O2: Latte Large + Oat = 220 + 50 + 60 = 330, x2 = 660 (a beverage, 15:10 is inside happy hour: 10% = 66.00);
  Brownie x3 = 360, three bakery units so one cheapest (120) is free.
  I read "x2" as the *line quantity*, because Milk allows at most one oat per drink (Oat x2 would be invalid).
* O3: see Q4. O4: Americano Large + Oat + Extra shot x2 + Hazelnut = 180 + 40 + 60 + 100 + 35 = 415; Veg Wrap 2 x 260 = 520;
  Brownie 120; Croissant 2 x 150 = 300. Three bakery units (1 Brownie + 2 Croissant): the Brownie (cheapest) is free.
  17:00:00 is *not* inside happy hour (the window ends before 17:00:00).
* O5: Latte Regular + Almond = 220 + 70 = 290, plus Veg Wrap 260. The coupon applies (before 1 Dec); T1 does not (550 < 1,000).
* O6: Croissant x6 = 900 with 2 free (2 x 150 = 300); Americano Regular x2 = 360, 10% = 36.

Command: `./gradlew :domain:printAnswers` (section Q1), or the test `./gradlew :domain:test --tests "*SummaryTest*"`
(`Q1 payable of each Appendix B order and the day total`).

---

## Q2 - Cash total and card total

| | BDT |
|---|---:|
| **Cash** | **2,325** |
| **Card** | **2,589** |
| Sum (= Q1 total) | 4,914 |

By order: O1 cash 347; O2 card 876; O3 card 500 + cash 488 (a split, counted by its parts); O4 card 1,213; O5 cash 520; O6 cash 970.
Cash = 347 + 488 + 520 + 970 = 2,325. Card = 876 + 500 + 1,213 = 2,589.

Command: `./gradlew :domain:printAnswers` (Q2); tests `SummaryTest` (`TC-18...`, `O3 is a split payment...`).

---

## Q3 - Top item by units sold

**Croissant, 9 units.** Free bakery units count as sold: O1 1 + O4 2 + O6 6 = 9 (O6's 2 free ones are included).

Runners-up: Americano 4, Brownie 4, Iced Tea 3, Latte 3, Veg Wrap 3, Chicken Sandwich 2.

Command: `./gradlew :domain:printAnswers` (Q3); test `SummaryTest` -> `free bakery units count as sold`.

---

## Q4 - Step-by-step working for O3 (Iced Tea Large x3 + Chicken Sandwich x2, DEVS10, 16:59:00)

| Step | Working | Result | Rounding |
|---|---|---:|---|
| 1. Unit prices | Iced Tea Large = 120.00 + 30.00 = 150.00; Chicken Sandwich = 320.00 | | none |
| Line totals | 3 x 150.00 = 450.00; 2 x 320.00 = 640.00 | gross **1,090.00** | none |
| 2. P1 bakery 3-for-2 | no BAKERY units | 0.00 | - |
| 3. P2 happy hour | 16:59:00 is in [15:00:00, 17:00:00); only the BEVERAGE line: 10% of 450.00 = 45.000 | -**45.00** | exact, nothing to round |
| 4. Subtotal | 1,090.00 - 0.00 - 45.00 | **1,045.00** | |
| 5. Order discount | T1: subtotal >= 1,000 -> 80.00. C1 (DEVS10, valid, before 1 Dec): 10% of 1,045.00 = 104.500 -> 104.50, below the 120.00 cap | C1 wins: -**104.50** | exact |
| Discounted subtotal | 1,045.00 - 104.50 | **940.50** | |
| 6. VAT 5% | 940.50 x 5% = **47.025** = 4,702.5 poisha | **47.03** | **half-up** (.5 poisha goes up) |
| Total before rounding | 940.50 + 47.03 | 987.53 | |
| Payable | 987.53: the fraction .53 is at least .50, so it goes up | **988** | **half-up to whole BDT** |

The engine prints exactly this:

```
Iced Tea Large  x3 @ 150.00 = 450.00
Chicken Sandwich  x2 @ 320.00 = 640.00
Gross total                 1,090.00
P2 Happy hour  -45.00  (15:00:00-17:00:00)
Subtotal                    1,045.00
  T1 1,000+ order: 80 off: 80.00 [not used]
  C1 Coupon DEVS10: 104.50 [APPLIED]
Order discount              -104.50
Discounted subtotal         940.50
VAT 5%                      47.03
Total before rounding       987.53
PAYABLE                     988
```

Command: `./gradlew :domain:printAnswers` (Q4). The rounding rules are tested in `PricingTest` (`VAT 47_025 rounds half-up...`).

---

## Q5 - A card payment of 1,077 BDT, second by second

1,077 ends in `77`: Appendix D approves it at once and then never calls back. The timeline below was produced by
running the real `LegacyCardTerminal` with the real 15-second timeout (`./gradlew :domain:printAnswers`, section Q5):

| Time | What the app does | What is in the database |
|---|---|---|
| (before) | At *Checkout* the price was locked and the **client order id** was stored. | checkout `OPEN` |
| 0.00 s | Cashier presses *Charge card*. The card ref (a new UUID) is generated. | |
| 0.02 s | **One transaction commits the tender: `CARD 1,077.00 CHARGING`, with its ref.** Only after the commit, `charge(107700, ref)` is called, once, from the application scope. The terminal records APPROVED and drops the callback. Screen: "Waiting for the card terminal...". | tender `CHARGING` |
| 1 s ... 14 s | Nothing arrives. The app does **not** call `charge()` again and does not give up. The cashier can rotate the phone or leave the screen: the state is in Room, the waiting is in the application scope. If the process dies here, the next start runs `recoverAfterRestart()`, which only calls `queryStatus(ref)`. | tender `CHARGING` |
| 15.0 s | Timeout. `queryStatus(ref)` is asked **first**, before anything else. | |
| 15.14 s (first moment the run observed it) | The terminal answered `APPROVED`. The tender moved `CHARGING -> APPROVED` ("approved via status query"). | tender `APPROVED` |
| 15.15 s | **In the same transaction as that approval**: the order, its lines and its payments are written, receipt `T1-20261120-0001` is allocated, the checkout becomes `COMPLETED`. Only now is "Sale saved" shown. The upload is queued. | order `PENDING`, payable 1,077 |

**Charges at the terminal afterwards: exactly 1** (`terminal.attempts(ref) == 1`, printed by the command).

Tests: `CheckoutFlowTest` -> `TC-12 card amount 1077 gets no callback - after 15 s status is APPROVED - order paid - attempts is 1`
(`./gradlew :domain:test --tests "*CheckoutFlowTest*"`), and the process-death variants `TC-17 ...`.

---

## Q6 - TC-06 plus one more Brownie (20 Nov, 15:30, DEVS10)

**Payable: 1,216 BDT** (before: 1,094).

```
Latte Large +Oat +Extra shot +Vanilla  x2 @ 410.00 = 820.00
Croissant  x2 @ 150.00 = 300.00
Brownie  x3 @ 120.00 = 360.00
Gross total                 1,480.00
P1 Bakery 3-for-2  -120.00  (1 of 5 BAKERY units free)
P2 Happy hour  -82.00  (15:00:00-17:00:00)
Subtotal                    1,278.00
  T1 1,000+ order: 80 off: 80.00 [not used]
  C1 Coupon DEVS10: 120.00 [APPLIED] - capped at 120.00
Order discount              -120.00
Discounted subtotal         1,158.00
VAT 5%                      57.90
Total before rounding       1,215.90
PAYABLE                     1,216
```

**Why P1 did not change.** P1 frees `floor(bakeryUnits / 3)` units. Before there were 2 Croissant + 2 Brownie = 4 bakery units,
`floor(4 / 3) = 1`. With the extra Brownie there are 5, and `floor(5 / 3)` is *still* 1. The cheapest bakery unit is a
Brownie (120.00) in both cases, so P1 is -120.00 both times. (A second free unit would start at 6 units.)
The extra Brownie therefore costs its full 120.00 and the new order differs by:

* gross +120.00 (1,360.00 -> 1,480.00); P1 and P2 unchanged; subtotal 1,158.00 -> 1,278.00;
* the coupon is now 10% of 1,278.00 = 127.80, which is above the cap, so it is capped at **120.00** (before: 115.80);
* discounted subtotal 1,158.00; VAT 57.90; total 1,215.90 -> **1,216**.

Command: `./gradlew :domain:printAnswers` (Q6); test `PricingTest` -> `Q6 one more brownie - P1 stays 120 because floor(5 div 3) is still 1`
(`./gradlew :engine:test --tests "*PricingTest*"`).
