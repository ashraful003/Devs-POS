# Devs POS

An Android point-of-sale app (Kotlin, Jetpack Compose, Room, WorkManager) built for the Devs Stream take-home
assessment. The graded part is the logic: exact prices, no double card charges, no lost sales, honest sync.
The UI is plain on purpose.

| Document | What is in it |
|---|---|
| [DECISIONS.md](DECISIONS.md) | Decisions D1-D6 and checkpoint answers C1-C4 |
| [ANSWERS.md](ANSWERS.md) | Answers Q1-Q6, each with the command that prints it |
| this file | Setup, architecture, trade-offs, what is unfinished |

## Setup

Requirements: JDK 17 or newer (Android Studio's bundled JDK is fine) and the Android SDK with platform 36.
Minimum Android version of the app: 8.0 (API 26).

```bash
./gradlew test                 # all unit tests: engine, domain, and the Robolectric tests of the app
./gradlew :app:assembleDebug   # builds app/build/outputs/apk/debug/app-debug.apk
./gradlew :domain:printAnswers # prints the numbers quoted in ANSWERS.md (takes ~20 s: it waits out a real 15 s timeout)
```

Windows: use `gradlew.bat`. If Gradle picks a JDK that is too new, point `JAVA_HOME` at JDK 17-25.
Open the project folder in Android Studio and run the `app` configuration to install it on a device or emulator.

Versions: Gradle 9.3.1, Android Gradle Plugin 9.1.0, Kotlin 2.3.20, Compose BOM 2025.12.00, Room 2.8.5,
WorkManager 2.11.2. They are all in [gradle/libs.versions.toml](gradle/libs.versions.toml).

## The data-driven rule

Nothing in the UI or in the engine knows a product id, a price, a limit or a promotion. Everything comes from
the catalog JSON that the fake API serves:

* [domain/src/main/resources/fakeserver/catalog_v1.json](domain/src/main/resources/fakeserver/catalog_v1.json) is
  Appendix A. `catalog_v2.json` is the "next version" (Latte base 240.00) that the Dev tab can publish.
* To test with another catalog, edit these files (same format: products, sizes, modifier groups with
  `max` / `maxDistinct` / `maxPerOption`, `rules`, `promotions`, `tax`) and rebuild. The fake API is *inside* the app,
  so the catalog travels with the APK.
* `engine/src/test/.../PricingTest` has tests that run the engine against *different* rules and tests that change a
  limit in the data and watch the verdict change, to prove nothing is hard-coded.

## Architecture

Three Gradle modules. The two that matter most have no Android dependency, so they run as plain JVM tests.

```
:engine   pure Kotlin    money, validate(), priceOrder()            no I/O, no clock, no Android
:domain   pure Kotlin    everything that must be reliable           (+ the unchanged Java LegacyCardTerminal)
:app      Android        Room, WorkManager, Compose, DI container   thin glue
```

**`:engine`** (Parts A and B). `Money` does half-up integer arithmetic on `Long` poisha. `validate(selection, product,
catalog)` returns *all* violations. `priceOrder(lines, catalog, coupon, serverTime)` follows the six steps in the
brief and returns a full `PriceBreakdown` (every step, every candidate discount), which is what gets stored and shown.

**`:domain`** (Parts C, D, E and the fake API). Business rules written against ports, so they are tested without a phone:

* `store/PosStore` is the persistence port (`transaction { ... }` plus observable queries). Room implements it in `:app`;
  `InMemoryPosStore` implements it in tests. Both run the *same* rules.
* `time/ServerTimeKeeper` is the server clock (D1).
* `payment/LegacyCardGateway` wraps the Java terminal into a `suspend` function (C2).
* `checkout/CheckoutService` is the sale state machine: lock price, cash, card, split, resolve unknown, cancel, recover.
* `sync/SyncEngine` uploads in creation order; `server/FakeServer` is Appendix C; `catalog/CatalogRepository` caches the catalog.
* `summary/summarize` is the sales summary (a pure function of the day's orders); `seed/SeedLoader` loads Appendix B.

**`:app`** (Android). `data/db` has the Room entities, DAOs, mappers and `RoomPosStore`; `data/server` has a second Room
database (`fake_server.db`) that stores what the fake server received; `worker/SyncWorker` connects `SyncEngine` to
WorkManager; `ui/` has the Compose screens.

### Dependency injection

Manual, in one place: [AppContainer.kt](app/src/main/kotlin/com/devsstream/pos/AppContainer.kt). `PosApp` creates it once
per process and calls `start()`. The container owns an application-wide `CoroutineScope`, so a card charge or an upload
that has started is never tied to a screen: rotating the phone or leaving the screen cannot cancel it. Screens get the
container through `PosViewModel` (created by an explicit `PosViewModelFactory`) and `SyncWorker` gets it from `PosApp`.
There is no DI framework: one object with ~20 properties did not need one.

### How a sale flows

```
Menu ──customise (validate, live)──► Cart (priceOrder with SERVER time, live)
   Checkout ─► price LOCKED + clientOrderId written to Room         (checkout row, status OPEN)
      cash ─► tender RECEIVED                                       (one transaction)
      card ─► tender CHARGING + fresh cardRef written to Room ─► THEN charge() runs in the app scope
                callback / 15 s timeout + queryStatus / recovery  ─► one guarded transition ─► APPROVED | DECLINED | UNKNOWN
      when tenders cover the amount: order + lines + payments + checkout COMPLETED are written in ONE transaction
   "Sale saved" is shown only after that commit ─► SyncScheduler.kick ─► SyncWorker ─► SyncEngine ─► fake API
```

The checkout screen is driven by the database (`openCheckout` flow), not by screen state: after rotation, a crash or a
restart the cashier lands on the same checkout with every tender as it was written.

## Where each acceptance test lives

| Case | Automated test | By hand in the app |
|---|---|---|
| TC-01..04 validation | `engine` `ValidationTest` | Menu: Latte (no size), Americano + 3 extra shots, Latte + hazelnut... the red messages list *all* violations and "Add to order" stays disabled |
| TC-05..08 pricing | `engine` `PricingTest` | Order tab shows the full breakdown; Dev tab sets the server time (e.g. `2026-11-20 15:30`); coupon field |
| TC-09 phone clock | `domain` `ServerTimeTest` | Change the phone's date in Android settings; the header clock does not move |
| TC-10..13 payments | `domain` `CheckoutFlowTest`, `app` `UiFlowTest` | Checkout: cash, card, "Cash part" + card; card amounts ending in 13 / 77 / 55 are the terminal's decline / lost callback / double callback |
| TC-14..16 sync | `domain` `SyncTest`, `app` `RoomLayerTest` | Dev tab: failure mode `ALWAYS_IO` (no network), then `NONE`; "Kill app after next server save" for TC-15 |
| TC-17 rotation / death | `CheckoutFlowTest`, `UiFlowTest` | Rotate during "Waiting for the card terminal"; Dev tab "Kill app now" |
| TC-18 summary | `domain` `SummaryTest`, `RoomLayerTest` | Summary tab: "Load Appendix B orders" |

Test counts at the last full run: engine 36, domain 55, app 13 (Robolectric), **104, 0 failures**.

### What the Robolectric tests in `:app` prove, and what they do not

They start the real `PosApp`, use real SQLite (Room), the real `SyncWorker`, and drive the real Compose screens:
customise a Latte, check out, rotate the activity, pay (cash, then part cash + card), see "Sale saved" and then the order
in the Orders list. The Room tests check the database guarantees: a failed transaction leaves nothing behind, receipt
numbers and client order ids are unique, a split card + cash sale charges the terminal once, uploads keep creation order
and stay idempotent, and the Appendix B day adds up to 4,914 / 2,325 / 2,589.

Two things are tested in `:domain` against the in-memory store rather than in Room (Room implements the same `PosStore`
port): "the card tender is on disk before `charge()` runs" (test `D3 ...`) and the card/sync state machines. That the
receipt can only appear after the commit is a property of the code, not a separate test: it is shown from the
`onOrderSaved` callback, which runs after the transaction returns.

They do **not** replace a run on a phone. See "Run on a real phone" and "Not verified" below.

## Run on a real phone

The debug APK was installed over adb on a Xiaomi 23106RN0DA (HyperOS 2.0, Android 15, 720x1600) and driven through the
real screens, with the real WorkManager and the real process being killed. Result by acceptance case:

| Case | On the phone |
|---|---|
| TC-01..TC-05 | pass (size required, shots max 2, R1/R2 messages, X = 410.00, Y = 310.00, Z = 180.00) |
| TC-06 | pass at server time 2026-11-20 15:30: P1 120, P2 82, C1 115.80, VAT 52.11, payable 1,094 |
| TC-07 | pass at 17:00: no happy hour, C1 capped at 120.00, VAT 56.00, payable 1,176 |
| TC-08 | pass at 2026-12-01 15:30: coupon expired, T1 80, VAT 53.90, payable 1,132 |
| TC-09 | pass: with the phone clock set to 2026-11-19 09:00 (auto time off), the Order tab still said 1,094, the receipt was `T1-20261120-0007`, the Summary day was 2026-11-20, and a force-stop + relaunch kept the server clock on 20 Nov |
| TC-10..TC-13 | pass (split card 600 + cash, decline, 15 s timeout then status query with one `charge()` call, one CARD payment) |
| TC-14..TC-16 | pass (orders kept offline and uploaded in order, process killed after the server saved: no duplicate, 5 attempts then FAILED then Retry) |
| TC-17 | pass: rotation during a charge, and `force-stop` during a charge (tender comes back UNKNOWN, `charge()` is not called again) |
| TC-18 | pass on a freshly cleared app: 4,914 / cash 2,325 / card 2,589 / Croissant 9 |

### Conditions that the JVM tests cannot create

| Condition | What I did on the phone | Result |
|---|---|---|
| Really no network (Checkpoint C4) | Wi-Fi and mobile data switched off (not airplane mode), phone clock on 19 Nov, 3 sales | Saved at once as `PENDING` with receipts `T1-20261120-0008..0010` (the 20th, by server time); nothing uploaded while offline; after the clock and network were right they went up by themselves, in creation order, server has exactly 5 orders / 5 distinct client ids |
| App restricted in the background | `RUN_ANY_IN_BACKGROUND` denied + standby bucket `restricted`, app left for more than a minute | Upload held back for 94 s (JobScheduler: everything satisfied except the background restriction); the first order went up ~60 s after the restriction was lifted, without opening the app |
| Deep Doze | `dumpsys deviceidle force-idle` | Upload held back for 74 s; 11 s after the maintenance window opened both orders were uploaded, in order, app never opened |
| Small phone | display forced to 360 x 640 dp | full sale works; see defect 4 |
| Tablet-shaped display | forced to 800 x 1280 dp (portrait) and 1280 x 800 dp (landscape) | full sale works, nothing cut off; the layout just stretches, it is not tablet-optimised |
| Largest font | font scale 2.0 | full sale works; the header gets tall and the clock sits tight against "Devs POS" (cosmetic) |
| Release build | R8 + resource shrinking, installed over the debug build (same debug signature) | launch, TC-18 (4,914 / 2,325 / 2,589 / Croissant 9), TC-06 (1,094), TC-12 (one `charge()`, approved by status query, then cash), TC-15 (process killed, "server already had it"), offline sales uploaded 8 s after the network came back |

`./gradlew :app:assembleRelease` makes `app/build/outputs/apk/release/app-release.apk` (about 1.5 MB, the debug one is about
12 MB). It is signed with the **debug key** so it can be installed for testing; a real release needs its own keystore
(`app/build.gradle.kts`). No hand-written keep rules were needed, so there is no project ProGuard file; only the default Android rules are used.

Not run in the release build: TC-09, TC-16, TC-17 and the Doze cases (they were run on the debug build).

### A second full pass, from the final project folder, and a replaced catalog

After the project was moved to its final folder, a fresh debug build was installed on the same phone (app data cleared)
and the acceptance cases were run again through the screens:

| Case | Result on the phone |
|---|---|
| TC-01..TC-04 | Add stays disabled; TC-04 lists both violations (`[syrup]`, `[R2]`) |
| TC-05 | X 410.00, Y 310.00, Z 180.00; Iced Tea shows no Milk or Shots group |
| TC-06 / TC-07 / TC-08 | 1,094 (C1 115.80 beats T1, VAT 52.11) / 1,176 (17:00:00, C1 capped 120.00) / 1,132 (1 Dec, "coupon expired") |
| TC-10 | card 600 approved + cash 500 tendered: "Give change: 6.00", one order, two payments |
| TC-11 | card 1,013 declined (INSUFFICIENT_FUNDS), no order, cash then completes the same sale; only approved/received tenders become `payments` |
| TC-12 / TC-13 | 1,077: "Waiting for the card terminal", after ~16 s "approved via status query", `charge()` calls 1; 1,055: two callbacks, one payment, one order |
| TC-14 / TC-15 / TC-16 | 3 sales offline saved at once and uploaded in creation order (server holds exactly the 3 new ones); server saved then app killed: `duplicate`, one server order; 5 failures: FAILED + Retry |
| TC-17 | configuration change (the display shape was switched to landscape and back) while waiting: same process, same tender; `force-stop` while waiting: tender comes back UNKNOWN, `charge()` calls 0, cashier confirms, exactly one CARD payment |
| TC-18 | 4,914 / 6 orders / Croissant 9 / cash 2,325 / card 2,589 |
| D5 | 3 unsynced Latte sales, then catalog v2: the server received catalog v1 prices (Latte 220.00, payable 208), a new Latte is 240.00 |

**The catalog really is replaceable.** A throw-away copy of the project got a different `catalog_v1.json` and no code change:
categories DRINK / DESSERT / MEAL (none of Appendix A's), three sizes on one drink and none on others, a group with
`max` + `maxPerOption`, a group with `maxDistinct` + `maxPerOption`, a requires rule and an excludes rule across groups, a
"2 for 1" on DESSERT, 20% off DRINK from 09:00 to 11:00, "500+ : 50 off", coupon SAVE15 (15%, cap 60.00, expires 31 Dec) and VAT
7.5%. On the phone the menu, the violation messages (`[R9]`, `[R10]`, `[milk2]`, `[extras]`), the unit prices and the
breakdown matched hand calculation: 1,202 at 10:30 with SAVE15, 1,441 at 11:00:00 (window end is exclusive, total
1,440.50 rounds half-up), 1,213 after the coupon expired. "Load Appendix B orders" on that catalog does not crash: it lists
which products are missing.

Two small things this pass found, both fixed: the Summary heading said "free **bakery** units count as sold" (a category name in
the UI code; it now says "units given free by a promotion"), and on a first launch with the server unreachable the catalog
was retried only once a minute (now every 3 s until it has loaded once; with the server back it loaded in 6 s).

Defects found only by doing this on the phone or by building the release, all fixed:

1. **Keyboard hid the payment buttons.** The app is edge-to-edge (target SDK 36), so `adjustResize` does nothing, and the
   Scaffold's padding was not consumed, so the screens' own `imePadding()` counted the navigation bar twice. With the
   keyboard open the Cash card was clipped, "Exact / Take cash" sat behind the keyboard, and a dead strip showed above it.
   Fix: `consumeWindowInsets(padding)` in `PosRoot`, and the checkout list scrolls the focused Cash / Card section above
   the keyboard.
2. **The keyboard's tick key did nothing.** Compose's default IME action does not close the keyboard, and Back at the root
   screen leaves the app. All one-line fields now use `ImeAction.Done` with `doneKeyboardActions()` (`Common.kt`).
3. **"added to the order" messages swallowed taps.** A snackbar, at the bottom and then at the top, always covered a
   control the cashier taps next (the Checkout button, then the category chips). Messages now replace the second line of
   the header for a few seconds, so they cover nothing.
4. **"Cash part" wrapped into two squeezed lines on a 360 dp phone.** The three cash buttons are now a `FlowRow`, so the
   third one moves to the next line when there is no room.
5. **The release build did not build.** `PosApp` is a WorkManager `Configuration.Provider` (on-demand start), but the
   default `WorkManagerInitializer` was still in the manifest; lint treats that as a fatal error in a release build
   (`RemoveWorkManagerInitializer`). It is now removed in `AndroidManifest.xml`.

Two things the clock tests showed that are not defects of the app, but are worth knowing:

* **A wrong phone clock can stop uploads.** With the clock on 19 Nov Android's own "is this network usable?" check failed
  (HTTPS certificates "not yet valid", the log says `CertPathValidatorException: Trust anchor ... not found`), the
  network never became *validated*, and WorkManager's `NetworkType.CONNECTED` constraint stayed unsatisfied. About a minute
  after the clock was right again the waiting orders went up. A real HTTPS call from the app would have failed the same
  way (the phone rejects the server's certificate). Sales are never blocked; only the upload waits.
* **WorkManager plans with the wall clock.** When the clock was moved back 35 days, the 15-minute safety-net job
  (`order-sync-periodic`) was registered with a +35 day delay. It put itself right a minute after the clock was
  corrected. Uploads started by a sale, by app start, by "Sync now" and by Retry were not affected. I did not add code for
  this; a `TIME_SET` receiver that re-registers the periodic job would be the fix if it ever matters.

One thing I could not explain: one test sale on the phone shows `tendered 200,523.00` for a 158.00 order. The same steps
repeated afterwards gave tendered 200.00 / change 42.00 every time. The phone was being handled with the keyboard open at
that moment, so I think "523" was typed by hand, but I did not prove it.

### Final QA and clean-up pass

Compiler warnings, Android lint and a search for unused code were run over the whole project (clean build, no build cache).
What they found, and what was done:

* **A race in the card wrapper.** `LegacyCardGateway` woke the waiting coroutine before it told the result sink, so
  `charge()` could return before the sink had seen the result. One full run failed on it (`C2a callback once`, expected 1,
  was 0). The sink is now told first, inside a `try/finally` that still wakes the coroutine.
* **A phone-clock value in every order.** `lastAttemptAtMs` stored `System.currentTimeMillis()`, the one clock the design
  says is never used, and nothing read it. The field is gone: the record, the Room column and the `device` parameter of
  `SyncEngine`. The Room schema stays at version 1 because nothing has been released; an install made before this change
  needs its app data cleared.
* **Raw enum names on the receipt.** A rejected coupon printed `coupon DEVS10: EXPIRED` or `UNKNOWN_CODE`. It now says
  `expired`, `not valid yet`, `not a known code` or `valid, but a better discount was used`. The VAT label was built from a
  `Double` (`5.0%`); it now uses integers (`5%`, `7.5%`) and its amount lines up with the other amounts. `BreakdownTextTest`
  covers both.
* **Lint and warnings.** Five redundant `!!` in a test, `SharedPreferences.edit(commit = true)` instead of a bare `commit()`,
  `mutableIntStateOf`, and a launcher icon (the app had none). Still reported on purpose: `OldTargetApi` (the target is 36;
  moving it needs a newer SDK platform and a new regression pass) and `DataExtractionRules` (`allowBackup` is already
  `false`, so nothing is backed up; the extra rules file would change nothing).
* **Unused code removed.** The `material-icons-core` dependency and an unused `ui-tooling-preview` catalog entry, five unused
  imports, `ServerTimeKeeper.requireNow`, `CheckoutView.totalChange`, a default-valued `allWarningsAsErrors` line and the
  empty ProGuard file. `InMemoryServerOrderStore` is only used by tests, so it moved to the test sources.
* **No comments in the source.** All `//`, `/* */` and KDoc comments are gone, except in `LegacyCardTerminal.java`, which
  the brief says to add unchanged. The reasoning that used to sit in them is in `DECISIONS.md` and `ANSWERS.md`.

## Trade-offs

* **Logic over looks.** Plain Material 3 screens, no in-app icons, no animations, a text receipt. The launcher icon is a
  plain vector.
* **Domain ports instead of Room everywhere.** More files, but the money-critical rules run in milliseconds on the JVM,
  and the Room implementation is tested separately against the same expectations.
* **Money as `Long` poisha, percentages in basis points, half-up in integer arithmetic.** No `Double` anywhere in money.
* **One checkout at a time.** A terminal serves one customer; it keeps the state machine and the UI simple.
* **The upload payload is stored text.** The JSON that is POSTed is built once, when the order is saved, and kept
  byte-for-byte. It is never rebuilt from today's catalog (D5).
* **WorkManager backoff has a 10 s floor.** Five failed uploads therefore take ~2.5 minutes when nobody presses
  "Sync now" (10 + 20 + 40 + 80 s). "Sync now" is one attempt per press.
* **The fake API runs in the same process.** Latency (300-2000 ms), failures (20% IOException, 10% HTTP 500 after saving)
  and its own clock (150 s ahead) are all simulated as the brief says.

## Appendix B seed data

The seed orders are in [appendix_b_orders.json](domain/src/main/resources/seed/appendix_b_orders.json). They are priced
by the engine at each order's own server time (no price is stored in the file), so every number in ANSWERS.md is
recomputed from the file. One reading needs saying: in O2 ("Latte Large + Oat x2") I take `x2` as the *line
quantity* (two lattes, each with oat), because the Milk group allows one oat per drink and "Oat x2" would be invalid.
If you read it differently, change that one line of the file.

## Not verified / unfinished

Stated plainly, so nothing here is a surprise:

* **Run on one phone only** (see "Run on a real phone"), plugged in. The things that remain unverified:
  a **reboot** while the clock is wrong (the `BOOT_COUNT` bridge in `AnchoredClock` has only its JVM tests), airplane mode
  itself (Wi-Fi and mobile data were switched off instead), HyperOS's own per-app battery and autostart switches (not
  reachable from adb; I used the Android-level restricted state and forced Doze instead), a real tablet (the large
  screens were emulated with a display-size override), and a release build signed with a real key.
* **The simulated terminal forgets everything when the process dies** (`LegacyCardTerminal` keeps its state in memory).
  After a real process death during a charge, `queryStatus` answers `NOT_FOUND`, so the tender becomes `UNKNOWN` and the
  cashier decides ("Customer WAS charged" / "was NOT charged"). With a real terminal the status query would answer.
  In every case the app never calls `charge()` a second time for a reference that may have been charged.
* **Order board (Part F):** a minimal list fed by the fake server's event flow ("Live board" under Orders).
* **GitHub Actions:** [.github/workflows/test.yml](.github/workflows/test.yml) runs `./gradlew test` and builds the debug
  and release APKs. It has not run on GitHub yet (this folder is not a git repository; see below).
* No release keystore (the release build uses the debug key, see above), no printing (the receipt is on screen), no
  accessibility or translation work, no tablet layout.
* **Git history:** the folder has not been put under git, so there are no commits yet.
* **Hours:** *to be filled in by the author with the real number of hours spent.* I am not putting a made-up figure here.
