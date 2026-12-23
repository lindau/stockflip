# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Build & Test Commands

```bash
# Build debug APK
./gradlew assembleDebug

# Run all unit tests
./gradlew testDebugUnitTest

# Run a single test class
./gradlew testDebugUnitTest --tests "com.stockflip.AlertEvaluatorTest"

# Run instrumented tests (requires device/emulator)
./gradlew connectedDebugAndroidTest

# Clean build
./gradlew clean
```

Unit tests are network-free and include MockWebServer fixtures for Yahoo chart responses.

> **OBS för Claude Code:** Kör aldrig `./gradlew`-kommandon som bakgrundsprocess (`run_in_background`). Kör alltid synkront — Gradle-daemons startar underprocesser som inte avslutas när bakgrundsprocessen tappas. Återställningskommando om zombie-daemons uppstår: `./gradlew --stop`

Live/network tests in `YahooFinanceServiceTest.kt` are annotated with `@Ignore` — remove the annotation to run them manually. Recommended test symbols: `VOLV-B.ST` (Swedish), `AAPL` (US), `BTC-USD` (crypto), `EQNR.OL` (Norway).

## Architecture

### MVVM with Room + WorkManager

- **`MainViewModel`** — central ViewModel with `watchItemUiState` (list of `WatchItemUiState`). Holds `StockPairDao` only for backup export/import. Calls `MarketDataService` directly to refresh prices; updates Room then emits updated objects directly (not re-queried from DB) because `@Ignore` fields like `currentMetricValue` aren't persisted.
- **`StockDetailViewModel`** — ViewModel for the per-stock detail screen. Fetches all data via a single `getStockDetailSnapshot()` call to keep price and previousClose from the same response. Observes alerts via Room `Flow`.
- **`StockSearchViewModel`** — search ViewModel backed by `StockRepository` with a 5-minute in-memory cache.

### Domain Model

**`WatchType`** (sealed class) — defines the type of an alert:
- `PricePair` — spread between two tickers
- `PriceTarget` — single stock above/below a price
- `PriceRange` — price within [min, max] (**UI-deprecated**: removed from quick-actions panel; existing watches still evaluate correctly)
- `DailyMove` — daily % change threshold (UP/DOWN/BOTH)
- `ATHBased` — drawdown from 52-week high (percentage or absolute SEK)
- `KeyMetrics` — fundamental metric (PE, PS, Dividend Yield)
- `Combined` — recursive AND/OR/NOT of `AlertExpression` nodes

**`AlertRule`** (sealed class) — the evaluatable form of a condition, used by `AlertEvaluator`. Parallel to `WatchType` but separate so evaluation logic is pure and testable.

**`AlertExpression`** (sealed class) — tree of `Single(AlertRule)`, `And`, `Or`, `Not` for combined alerts.

**`AlertEvaluator`** (object) — pure evaluation logic; takes an `AlertRule` + one or two `MarketSnapshot` objects and returns a boolean. Contains all trigger conditions.

**`ExpressionEvaluator`** (object) — recursively evaluates `AlertExpression` trees (`Single`, `And`, `Or`, `Not`) for `Combined` watch types. Delegates leaf evaluation to `AlertEvaluator`.

### Data Layer

**`StockPairDatabase`** (Room, version 18) — sju entiteter: `StockPair` (legacy), `WatchItem`, `MetricHistoryEntity`, `TriggerHistoryEntity`, `StockNote`, `InsiderTransactionEntity`, `PodcastObservationEntity`. `WatchType` is stored as a pipe-delimited string via `WatchTypeConverter`. Explicit migrations MIGRATION_4_5 through MIGRATION_17_18 are defined; schema files are exported to `app/schemas/`. `StockPair` är legacy: den visas inte i UI och prisuppdateras inte längre, utan finns kvar för backupformat och migrering (par skapas som `WatchItem` med `PricePair`).

**`MarketDataService`** (interface) — abstraction over Yahoo Finance. Implemented by `YahooFinanceService` (singleton object using Retrofit + OkHttp with cookie jar). `YahooMarketDataServiceImpl` delegates to this. Inject the interface in ViewModels and use cases to enable fake implementations in tests.

**`StockRepository`** — handles stock symbol search (Yahoo Finance autocomplete), with a TTL cache. Prioritizes exact ticker matches, then Swedish stocks, then alphabetical.

**`MetricHistoryRepository`** / **`MetricHistoryService`** — stores historical key metric values (PE, PS, Dividend Yield) in `metric_history` table for trend tracking.

### Background Updates

**`StockPriceUpdateWorker`** (WorkManager `CoroutineWorker`) — scheduled periodic work that evaluates all `WatchItem` alerts, fires push notifications when alert conditions are met, then re-schedules itself via `StockMarketScheduler`.

**`MetricHistoryUpdateWorker`** (WorkManager `CoroutineWorker`, in `workers/`) — separate periodic worker that fetches and stores historical key metric values for trend tracking.

**`StockMarketScheduler`** — determines update interval: 1 minute during market hours, 60 minutes outside. Handles Stockholm, US, LSE, Xetra, TSE, OSE exchange hours. Market hours are relative to each exchange's time zone.

### UI

Hela UI:t är **Jetpack Compose** (Material 3), med `AppActivity` som enda Activity (launcher):
- `ui/nav/` — `AppShell` (tre flikar: Bevakningar · Marknad · Inställningar) och rutter (`Routes`): aktiedetalj `stock/{symbol}`, pardetalj `pair/{id}`, `document/{asset}` (manual/ändringslogg i låst WebView).
- Varje skärm är en tillståndslös `*Screen` plus en `*Route` som kopplar mot ViewModel: `ui/watchlist`, `ui/market`, `ui/settings`, `ui/stockdetail`, `ui/pairdetail`, `ui/createwatch` (bottom sheets för skapa/redigera: pris m.fl., aktiepar, kombinerad).
- Delade komponenter i `ui/components/`; tema (färg, Inter, former, spacing) i `ui/theme/`. Tema-val (`ThemeMode`) sparas i `settings/night_mode`.
- Notis-deep-links (`AppActivity.EXTRA_*` + HMAC-token, `NotificationNavigationSecurity`) tolkas i `AppActivity.routeFromIntent`.
- Pardetaljen (`ui/pairdetail/PairDetailScreen`) är i samma platta stil; `PairPerformanceChart` (grafen) är oförändrad.

### Key Conventions

- UI state is represented by the `UiState<T>` sealed class (`Loading`, `Success`, `Error`).
- `WatchItem` uses the **copy-and-mutate** pattern for `@Ignore` fields (e.g. `withCurrentPrices`, `withCurrentMetricValue`) because Room doesn't persist them.
- Spam protection on alerts: each `WatchItem` has `isTriggered` + `lastTriggeredDate`; use `canTrigger(today)` before firing a notification, `markAsTriggered(today)` after.
- Stock tickers for the Swedish market use the `.ST` suffix (e.g. `VOLV-B.ST`).
- Price formatting uses Swedish locale (`sv_SE`) with `#,##0.00` pattern.
- Code comments are mixed Swedish/English (Swedish is common in business logic).
- Direction for `PriceTarget` and `KeyMetrics` is **auto-inferred at save**: if current value ≥ target → `BELOW`, else `ABOVE`. No direction field exists in the dialogs.
- Pull-to-refresh uses M3 `PullToRefreshBox`. Always reset the refreshing flag in both `Success` and `Error` states.
- **Coroutine job-hantering:** Om `viewModelScope.launch` anropas från en funktion som kan triggas flera gånger (t.ex. vid användarinteraktion), spara alltid `Job`-referensen och avbryt föregående job innan ett nytt startas. Annars kan en äldre coroutine skriva ett gammalt `Error`-tillstånd ovanpå ett nyare lyckat resultat. Mönster: `private var myJob: Job? = null` / `myJob?.cancel(); myJob = viewModelScope.launch { ... }`
- **Tester med StockDetailViewModel:** Använd INTE `advanceUntilIdle()` i tester som skapar en `StockDetailViewModel`. `observeAlerts()` samlar en oändlig `MutableStateFlow` vars `fetchPricesForItems()`-anrop schemalägger ny work, vilket gör att `advanceUntilIdle()` aldrig terminerar (hänger testsviten i timmar).
- **Tester med MainViewModel:** Använd `runBlocking` istället för `runTest` i tester som skapar en `MainViewModel`. `startAutoRefresh()` kör en `while(true)`-loop som gör att `runTest`'s interna `advanceUntilIdle()` aldrig terminerar.
- **Live nätverkstester:** Alla testklasser som gör riktiga nätverksanrop (t.ex. `YahooFinanceServiceTest`) MÅSTE ha `@Ignore` på klassnivå. De får inte köras automatiskt i CI/CD eller vid vanlig `./gradlew testDebugUnitTest`.
- **Robolectric:** Sätt `includeAndroidResources = false` i `testOptions` (i `build.gradle`). `includeAndroidResources = true` triggar Robolectric SDK-instrumentering för ALLA unit tests, även de utan `@RunWith(RobolectricTestRunner::class)`. Importera aldrig `org.robolectric.*` i testklasser som inte aktivt använder Robolectric-runnern.

## Dokumentation

Användarhandboken finns i `docs/MANUAL.md` (appen kopierar den vid bygget):
- `docs/MANUAL.md` — läsbar direkt i repot
- Appen får sin kopia av manualen (och ändringsloggen) automatiskt vid bygget (Gradle-uppgiften `copyDocsToAssets`, till `build/generated/docs-assets`). Redigera bara `docs/`; visas i Inställningar → Hjälp via `DocumentScreen`
- `docs/DOCUMENTATION_MAP.md` — översikt över aktiv dokumentation, referenser och genererat material

När en ny bevakningstyp, UI-funktion eller ett användarflöde läggs till eller ändras, uppdatera `docs/MANUAL.md`. Detta gäller speciellt:
- Nya bevakningsttyper eller ändringar i befintliga (trigger-villkor, engångs/återkommande)
- Ändringar i hur notiser fungerar eller vad som händer vid utlösning
- Ny navigation eller nya flikar
- Ändringar i hur "Ny"-märket eller triggad-badge visas
