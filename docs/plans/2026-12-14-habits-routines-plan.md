# Habits, routines, and daily plans implementation plan

## What changes

Users create recurring habits, grouped routines, and one-off daily plans either by talking to Olli in chat or from a dedicated **Plan** bottom-navigation tab in Android. Habits use frictionless binary check-offs (no dry duration or hour tracking), support full recurrence patterns (daily, weekdays, alternate or every-N days, specific weekdays, weekly targets, monthly schedules, and one-off daily plans), and render calm breathing GitHub commit blocks paired with inline affirmations and gentle fading-habit check-ins. Beneath this feature, `PR-0` upgrades Mealsy's backend and agent pipeline for 10,000+ concurrent users and plug-in tool extensibility so future capabilities (symptoms, medications, sleep, workouts) register cleanly with zero edits to `coaching.py` or `orchestrator.py`.

Reference prototype (throwaway HTML artifact):
`/home/aswinmanohar/.gemini/antigravity/brain/d179bb8b-fac5-4403-a6f8-aea01f7cec56/habits-routines-prototype.html`

## Architecture for 10,000+ users and future tool extensibility

Four structural upgrades address scaling and extensibility bottlenecks before building the habit domain on top.

1. **Declarative capability registry (`src/backend/agent/capabilities.py`)**: each capability (`memory`, `habits`, and future `symptoms`, `workouts`, `medications`, `sleep`) registers one `Capability` object holding its `name`, `feature_flag`, Pydantic AI `FunctionToolset[CoachDeps]`, short `prompt_rules`, and optional Redis-cached `context_provider`. Adding a future domain takes one module and one registry entry, with zero edits to `coaching.py` or `orchestrator.py`.
2. **Intent-scoped tool loading**: `parse_query()` already runs with thinking disabled on every coaching turn. Extending `QueryParsed` with `domains: list[DomainName]` lets `generate_response()` attach only the toolsets and prompt rules relevant to that message. Prompt token count, latency, and tool-selection accuracy stay flat O(1) as Mealsy scales from 2 capabilities to 20.
3. **Unified `CoachAction` chat envelope**: `CoachDeps` holds one list `actions: list[CoachAction]` (a Pydantic discriminated union on `kind`, such as `routine_saved`, `habit_logged`, `symptom_logged`, `memory_saved`). `orchestrator._handle_coaching` emits one stable `actions` array on `/meals/log`, and Android parses it through a sealed interface where unknown `kind` values degrade safely so older app builds never break when the backend ships a new tool.
4. **10,000-user database, cache, and global timezone readiness**:
   - **Connection pooling (`src/backend/db/session.py`)**: configure explicit `pool_size`, `max_overflow`, `pool_recycle`, `pool_timeout`, and `statement_cache_size=0` for Supabase Supavisor transaction pooling (port 6543) so multiple Railway workers do not exhaust connections or fail on prepared statements.
   - **Parallel context and Redis read caching (`src/backend/agent/context.py`, `src/backend/db/redis_client.py`)**: run independent `build_context()` reads in parallel via `asyncio.gather` and cache compact per-user daily routine summaries (`habits:summary:{user_id}:{date}`, TTL 24h) with write-through invalidation on habit or log mutations.
   - **Per-user IANA timezone (`user_goal.timezone`, `src/backend/core/nutrition_day.py`)**: replace the single global server timezone with an optional `user_goal.timezone` column (defaulting to `tunables.day.timezone`, synced from Android's `TimeZone.getDefault().id`) so daily plans, alternate-day cycles, and GitHub commit blocks align with each user's local day worldwide.

## Domain model

Three PostgreSQL tables separate intent from history with one source of truth (no stored streak counts, no `completed_today` flags, no duration tracking columns).

1. `routine`: optional named grouping (`id`, `user_id`, `name`, `icon`, `sort_order`, `archived_at`, `created_at`, `updated_at`). A standalone habit leaves `routine_id` null.
2. `habit`: recurring habit rule or one-off daily plan entry (`id`, `user_id`, `routine_id`, `entry_kind`, `title`, `category`, `schedule_kind`, `interval_days`, `days_of_week`, `day_of_month`, `target_per_period`, `scheduled_date`, `scheduled_time`, `notes`, `source`, `active_from`, `archived_at`, `sort_order`, `created_at`, `updated_at`).
   - `entry_kind` check enum: `habit` (recurring routine item) or `daily_plan` (one-off planned item).
   - `category` check enum: `hydration`, `movement`, `nutrition`, `mindfulness`, `sleep`, `hygiene`, `custom`.
   - `schedule_kind` check enum supporting varied frequencies:
     - `daily`: every day (`interval_days = 1`).
     - `weekdays`: Monday through Friday.
     - `every_n_days`: alternate days (`interval_days = 2`) or every N days (`interval_days >= 2`), anchored deterministically to `active_from`.
     - `custom_days`: chosen ISO weekdays in `days_of_week` (1 = Mon to 7 = Sun), for example Mon, Wed, Fri.
     - `weekly_target`: flexible N times per week (`target_per_period` in `1..7`), for example 3 workouts a week.
     - `monthly`: either a fixed day of month (`day_of_month` in `1..31`, clamped to month length on read) or flexible N times per month (`target_per_period` in `1..31`).
     - `once`: one-off daily plan item on `scheduled_date` (paired with `entry_kind = 'daily_plan'`).
   - PostgreSQL check constraints enforce that each `schedule_kind` populates only its valid fields so illegal schedules are unrepresentable.
   - `scheduled_time` is optional (`Time | None`, for example `07:00`) for users who want a time anchor; habits without a time appear under flexible today items.
   - `source` check enum: `user`, `coach`.
3. `habit_log`: immutable daily completion record (`id`, `user_id`, `habit_id`, `log_date`, `status`, `source`, `completed_at`, `updated_at`).
   - `log_date` resolves via `nutrition_today(tz=user_tz)`.
   - `status` check enum: `done`, `skipped`.
   - Unique constraint on `(habit_id, log_date)` makes UI taps, offline retries, and coach check-offs strictly idempotent via upsert.
   - Indexes on `(user_id, log_date DESC)` and `(habit_id, log_date DESC)` keep daily plan and 16-week heatmap reads single-query indexed scans.
   - Owner-only RLS policies (`auth.uid() = user_id`) apply to all three tables.

## Habit visual polish, affirmations, and gentle check-ins (Variant A locked)

- **Compact, elegant GitHub commit blocks**: the **Habits** tab replaces tall 7-row walls with a sleek 3-row x 14-column grid (42 recent days, 10dp rounded tiles with 4dp gaps, only 38dp tall, fitting cleanly across the card width with zero horizontal scrolling). Unscheduled rest days on alternate-day, weekly, or monthly habits render as quiet muted dots rather than empty "missed" blocks, so the grid stays calm and truthful to the user's frequency.
- **Juno-inspired Habit action sheet**: tapping any habit opens a three-group bottom sheet with **Mark as done**, **Change time**, **Talk to Olli about it** (pre-seeds chat about that habit), **Edit habit and frequency**, **Skip today** (records `status = 'skipped'` for that date without deleting the rule), and **Pause or remove habit**.
- **Human rhythm over dry counters**: card headers display plain frequency and current rhythm (for example `"Daily · 6 of 7 this week"`, `"Every other day · On rhythm"`, `"3x a week · 2 of 3 done"`, `"Monthly · Done for Dec"`) instead of raw lifetime day counts or hour totals.
- **Deterministic `HabitPulse` affirmations and fading check-ins (zero LLM cost at 10,000+ users)**: `src/backend/habits/service.py` evaluates each habit's recent scheduled occurrences into one of four states (`STEADY`, `BUILDING`, `FADING`, `NEW`) and renders one quiet inline line inside the bottom of the habit card (no stacked loud cards above every grid):
  - `STEADY`: warm encouragement ("You are keeping this up well. Morning hydration is sticking.").
  - `BUILDING`: gentle momentum note ("Two of three sessions done this week. One more hits your goal.").
  - `FADING`: when a user misses 4+ consecutive scheduled occurrences (or 10+ days for daily habits), the card asks gently whether to keep it, adjust frequency, or pause, with two one-tap actions: **Adjust with Olli** (opens Chat pre-seeded to reschedule or lighten it) and **Pause habit** (archives cleanly without erasing past blocks).
- **Calm completion moment**: finishing all scheduled items on **Today** updates the single olive hero card with a warm closing note.

## Bottom navigation placement

**Plan** gets its own dedicated bottom navigation icon inside `BottomNavPill`. To keep the 340dp floating pill balanced around the centered `OliveFab` (2 icons left, FAB center, 2 icons right), **Home** and **Plan** sit on the left of the FAB, and **Trends** and **Chat** sit on the right. **My Meals** moves to a row on **Home** (matching `feat/profile-nav` commit `5ce9955`).

## PR landing order and dependency graph

| PR ID | Scope | Branches from | Waits for | Review-gated | Exclusive files touched |
|---|---|---|---|---|---|
| `PR-0` | Capability registry, `CoachAction` envelope, DB pool tuning, parallel `build_context`, per-user `timezone` | `feat/android-app` | None | No | `src/backend/agent/capabilities.py`, `src/backend/agent/actions.py`, `src/backend/agent/coaching.py`, `src/backend/agent/orchestrator.py`, `src/backend/agent/context.py`, `src/backend/db/session.py`, `src/backend/core/nutrition_day.py`, `src/backend/db/migrations/versions/*_user_timezone.py`, `src/backend/db/models.py`, `src/backend/config/**`, `tests/test_capabilities.py`, `tests/test_context_budget.py` |
| `PR-4` | `:core:ui` breathing GitHub heatmap grid (with rest-day cells), plan row, routine card, inline pulse footer, and **Plan** nav icon | `feat/android-app` | None | Yes | `android/core/ui/src/main/java/app/mealsy/android/design/components/Habit*.kt`, `android/core/ui/src/main/java/app/mealsy/android/design/components/Routine*.kt`, `android/core/ui/src/main/java/app/mealsy/android/design/icons/MealsyIcons.kt`, `android/core/ui/src/test/**` |
| `PR-1` | Habits DB migration, ORM models, recurrence engine, `HabitPulse` state machine, Redis summary cache | `PR-0` | `PR-0` | No | `src/backend/db/migrations/versions/*_habits_routines.py`, `src/backend/db/models.py`, `src/backend/habits/**`, `src/backend/db/redis_client.py`, `tests/test_habits_service.py` |
| `PR-2` | FastAPI `/habits` and `/routines` endpoints | `PR-1` | `PR-1` | No | `src/backend/api/habits.py`, `src/backend/main.py`, `tests/test_habits_api.py` |
| `PR-3` | Habits capability registration, `routine_toolset` (supporting all recurrence kinds), GLiDE routing update, eval gate | `PR-1` | `PR-0`, `PR-1` | No | `src/backend/agent/routine_tools.py`, `src/backend/agent/capabilities.py` (1-line registration), `src/backend/agent/system_one.py`, `src/backend/config/tunables.yaml`, `src/backend/config/prompts/intent_system.md`, `eval/cases/**`, `tests/test_routine_tools.py` |
| `PR-5` | Android data layer, Room cache, **Plan** screen (Variant A), dedicated bottom-nav **Plan** tab | `feat/android-app` | `PR-2`, `PR-4` | Yes | `android/core/domain/src/main/kotlin/app/mealsy/domain/Habit*.kt`, `android/core/data/**`, `android/app/src/main/java/app/mealsy/android/ui/plan/**`, `android/app/src/main/java/app/mealsy/android/ui/AppNav.kt`, `android/app/src/main/java/app/mealsy/android/ui/home/HomeScreen.kt`, `android/app/src/main/res/values/strings.xml`, `android/app/src/test/**` |
| `PR-6` | Android unified `CoachAction` parser, chat inline routine card, **Plan with Olli** and **Adjust with Olli** handoffs | `feat/android-app` | `PR-3`, `PR-4`, `PR-5` | Yes | `android/core/domain/src/main/kotlin/app/mealsy/domain/CoachAction.kt`, `android/app/src/main/java/app/mealsy/android/ui/chat/**`, `android/app/src/test/java/app/mealsy/android/ui/chat/**` |

Migration numbering note: open branches already use `019_patient_safety_profile` (`chore/database-review`, `user_memory`) and `020_symptom_log` (`feat/symptom-logging`). Name `PR-0`'s revision `021_user_timezone` and `PR-1`'s revision `022_habits_routines`, chaining off the current `feat/android-app` head when cutting the branch.

---

## PR-0: Extensible capability registry and 10k-user foundations (`agent-scale-foundation`)

- [ ] **Depends on**: none (branches from `feat/android-app`).
- [ ] **Files edited**:
  - `src/backend/agent/capabilities.py`
  - `src/backend/agent/actions.py`
  - `src/backend/agent/coaching.py`
  - `src/backend/agent/orchestrator.py`
  - `src/backend/agent/context.py`
  - `src/backend/db/session.py`
  - `src/backend/core/nutrition_day.py`
  - `src/backend/db/models.py`
  - `src/backend/db/migrations/versions/20261214_021_user_timezone.py`
  - `src/backend/config/__init__.py`
  - `src/backend/config/tunables.yaml`
  - `tests/test_capabilities.py`
  - `tests/test_context_budget.py`
- [ ] **One change built**: introduce the declarative `Capability` registry and migrate `memory_toolset` onto it, add selective domain tool loading from `QueryParsed.domains`, introduce the typed `CoachAction` envelope on `CoachDeps` and `/meals/log`, configure asyncpg pool limits and Supavisor compatibility in `db/session.py`, parallelize `build_context()` reads, and add `user_goal.timezone` support in `nutrition_day.py`.
- [ ] **Result you see**: existing memory coaching works identically through the registry, `build_context()` runs independent DB and Redis reads concurrently, and adding a future capability requires zero edits to `coaching.py` or `orchestrator.py`.
- [ ] **Verification**:
  - [ ] **Unit**: `PYTHONPATH=src uv run pytest tests/test_capabilities.py tests/test_memory.py tests/test_context_budget.py tests/test_orchestrator.py` passes registry lookup, selective tool attachment, unknown-timezone fallback, and parallel context assembly; `uv run ruff check` reports zero findings.
  - [ ] **Live**: upgrade and downgrade migration `021` on throwaway Docker Postgres, verify `memory` capability tool call returns a `CoachAction` in `/meals/log`, and verify pool settings initialize cleanly against Docker Postgres.
  - [ ] **Perf**: benchmark `build_context()` median and p95 latency over 30 calls on trunk vs `PR-0`; fail if `PR-0` is slower than trunk or if pool checkout blocks under 50 concurrent coroutines (`asyncio.gather`).

---

## PR-1: Database schema, recurrence engine, HabitPulse, and Redis cache (`db-habits-schema`)

- [ ] **Depends on**: `PR-0`.
- [ ] **Files edited**:
  - `src/backend/db/migrations/versions/20261214_022_habits_routines.py`
  - `src/backend/db/models.py`
  - `src/backend/habits/__init__.py`
  - `src/backend/habits/service.py`
  - `src/backend/db/redis_client.py`
  - `tests/test_habits_service.py`
- [ ] **One change built**: add `routine`, `habit`, and `habit_log` tables with recurrence check constraints, composite indexes, and owner-only RLS policies, plus pure service functions for all recurrence kinds (`daily`, `weekdays`, `every_n_days`, `custom_days`, `weekly_target`, `monthly`, `once`), idempotent check-off upsert, archive preservation, binary plus rest-day heatmap cell states, deterministic `HabitPulse` evaluation (`STEADY`, `BUILDING`, `FADING`, `NEW`), and Redis caching for the compact daily routine summary (`habits:summary:{user_id}:{date}`).
- [ ] **Result you see**: a throwaway local Docker Postgres database upgrades cleanly to `022`, rejects invalid recurrence combinations at the database level, and returns typed daily plans, 16-week heatmaps with rest-day markers, and `HabitPulse` states from `backend.habits.service`.
- [ ] **Verification**:
  - [ ] **Unit**: `DATABASE_URL=postgresql+asyncpg://nutrichat:nutrichat@127.0.0.1:5411/<scratch_db> PYTHONPATH=src uv run pytest tests/test_habits_service.py` passes all 7 recurrence kinds (including leap-year / short-month clamping for `monthly` and alternate-day anchoring for `every_n_days`), timezone day boundaries, idempotent re-logs, Redis cache invalidation, archive preservation, and all 4 `HabitPulse` transitions; `uv run ruff check` passes.
  - [ ] **Live**: in an isolated worktree against throwaway Docker Postgres, run `alembic upgrade head`, `alembic downgrade -1`, `alembic upgrade head`, and confirm `\d+ habit_log` shows RLS enabled, unique constraint `(habit_id, log_date)`, and both indexes.
  - [ ] **Perf**: run `EXPLAIN (ANALYZE, BUFFERS)` on the 16-week heatmap query seeded with 15 habits and 1,680 `habit_log` rows; trunk baseline is n/a (new table); fail if execution exceeds 15 ms or uses a sequential scan on `habit_log`.

---

## PR-2: FastAPI habits and routines router (`api-habits-endpoints`)

- [ ] **Depends on**: `PR-1`.
- [ ] **Files edited**:
  - `src/backend/api/habits.py`
  - `src/backend/main.py`
  - `tests/test_habits_api.py`
- [ ] **One change built**: add authenticated Pydantic (`extra="forbid"`) CRUD and daily check-off endpoints with per-user rate limiting:
  - `GET /habits/plan?date=YYYY-MM-DD` (defaults to user's `nutrition_today`) returning scheduled habits and daily plan items for that date plus completion counts.
  - `GET /habits/heatmap?weeks=16` returning each active habit's recurrence label, current period rhythm label, `HabitPulse` state and message, and daily cells (`done`, `missed`, `rest`, `future`).
  - `POST /habits`, `PATCH /habits/{habit_id}`, `DELETE /habits/{habit_id}` (soft archive / pause).
  - `PUT /habits/{habit_id}/logs/{log_date}` (idempotent check-off) and `DELETE /habits/{habit_id}/logs/{log_date}` (uncheck).
  - `POST /routines` and `PATCH /routines/{routine_id}` for optional named routine groups.
- [ ] **Result you see**: authenticated requests create habits of any recurrence kind, check them off for the user's local day, and fetch both the daily plan and 16-week GitHub commit block payload with `HabitPulse` affirmations and strict user isolation.
- [ ] **Verification**:
  - [ ] **Unit**: `DATABASE_URL=... PYTHONPATH=src uv run pytest tests/test_habits_api.py` passes CRUD across all recurrence kinds, validation (`422` on invalid recurrence parameters), idempotent `PUT` check-off, and cross-user isolation (`404` for another user's `habit_id`); `uv run ruff check` and `bandit` pass.
  - [ ] **Live**: run local `uvicorn` against throwaway Docker Postgres in an isolated worktree, execute a scripted `curl` flow (create daily habit and alternate-day habit, `PUT` check-off, `GET /habits/plan`, `GET /habits/heatmap?weeks=16`, `DELETE` log), and assert the cell flips from `done` to `missed` while alternate rest days stay `rest`.
  - [ ] **Perf**: time 20 sequential `GET /habits/heatmap?weeks=16` requests (seeded with 10 habits x 112 days) and 50 concurrent `GET /habits/plan` requests; compare against trunk `GET /meals/today` p95 baseline; fail if `/habits/heatmap` p95 exceeds 100 ms or concurrent `/habits/plan` returns any 5xx or timeout.

---

## PR-3: Habits capability registration and GLiDE routing (`agent-routine-tools`)

- [ ] **Depends on**: `PR-0`, `PR-1` (parallel with `PR-2`).
- [ ] **Files edited**:
  - `src/backend/agent/routine_tools.py`
  - `src/backend/agent/capabilities.py` (register `habits` capability)
  - `src/backend/agent/system_one.py`
  - `src/backend/config/tunables.yaml`
  - `src/backend/config/prompts/intent_system.md`
  - `eval/cases/intent_routing.jsonl`
  - `tests/test_routine_tools.py`
- [ ] **One change built**: implement the `habits` `Capability` with `routine_toolset` (`get_routines`, `save_routine_plan`, `log_habit_completion`, `archive_habit`) gated behind `features.habits_routines`. Tool schemas distinguish `entry_kind` (`habit` vs `daily_plan`) and map natural language ("every other day", "3 times a week", "on the 1st of every month", "tomorrow morning") to typed `schedule_kind` parameters. Writes append typed `CoachAction` items, plug the Redis-cached routine summary into `context_provider` (`<= 250` chars), and update GLiDE and Gemini routing criteria so food-adjacent routine requests ("add 500ml water daily at 7am", "schedule meal prep every Sunday") route to `coaching`.
- [ ] **Result you see**: telling Olli in chat to create a mix of daily, alternate-day, weekly, monthly, and one-off items persists all of them in one batch tool call with the right recurrence rules and returns a typed `actions` payload, while ordinary nutrition turns load zero habit tools and pay zero extra latency.
- [ ] **Verification**:
  - [ ] **Unit**: `PYTHONPATH=src uv run pytest tests/test_routine_tools.py tests/test_capabilities.py tests/test_context_budget.py` passes batch creation across all recurrence kinds, idempotent check-offs, selective domain tool exclusion on ordinary meal questions, feature-flag off behavior, and context budget caps.
  - [ ] **Live**: run `python eval/gate.py --only intent_routing --runs 5 --baseline eval/baseline_intent_legacy.json` with new routine-creation and habit-check-off cases and verify zero regressions; run one live chat turn against throwaway Postgres creating daily, alternate-day, weekly, and monthly habits and verify all rows persist accurately and appear in `response["actions"]`.
  - [ ] **Perf**: measure median and p95 chat-turn latency for 10 ordinary nutrition questions on `PR-0` vs `PR-3` (with `features.habits_routines` enabled); fail if ordinary non-routine turn latency increases by more than 5 percent or loads `routine_toolset`.

---

## PR-4: Reusable breathing GitHub heatmap, plan components, and nav icon (`ui-heatmap-components`)

- [ ] **Depends on**: none (branches from `feat/android-app`, parallel with `PR-0` to `PR-3`).
- [ ] **Review-gated**: operator reviews light and dark Roborazzi goldens before merge.
- [ ] **Files edited**:
  - `android/core/ui/src/main/java/app/mealsy/android/design/components/HabitHeatmapGrid.kt`
  - `android/core/ui/src/main/java/app/mealsy/android/design/components/HabitPlanRow.kt`
  - `android/core/ui/src/main/java/app/mealsy/android/design/components/RoutineSummaryCard.kt`
  - `android/core/ui/src/main/java/app/mealsy/android/design/components/PlanWeekStrip.kt`
  - `android/core/ui/src/main/java/app/mealsy/android/design/icons/MealsyIcons.kt` (add **Plan** bottom-nav icon plus droplet, sun, walk, wind, check icons on the 24x24 2.0-stroke grid)
  - `android/core/ui/src/test/java/app/mealsy/android/design/components/HabitHeatmapGridGoldenTest.kt`
  - `android/core/ui/src/test/screenshots/Habit*.png`
- [ ] **One change built**: build zero-dependency Compose primitives following `android/CLAUDE.md` tokens (cream/beige/ink, Geist, tabular numerals, 8dp grid, pastel 36dp icon circles, no gradients, no drop shadows except FAB). `HabitHeatmapGrid` draws breathing 14dp rounded blocks with 5dp gaps and month labels on Compose `Canvas` (10 weeks visible, horizontally scrollable to 16 weeks), distinguishing `done` (olive), `missed` (divider), and `rest` (subtle dot) cells, plus inline `HabitPulse` affirmation and fading check-in footer (**Adjust with Olli** / **Pause habit**).
- [ ] **Result you see**: light and dark Roborazzi golden PNGs of `HabitHeatmapGrid` (daily, alternate-day, weekly, and fading states), `HabitPlanRow`, `RoutineSummaryCard`, `PlanWeekStrip`, and the updated `MealsyIcons` grid.
- [ ] **Verification**:
  - [ ] **Unit**: `cd android && ./gradlew :core:ui:ktlintCheck :core:ui:testDebugUnitTest :core:ui:verifyRoborazziDebug` passes with zero lint findings and matching light and dark goldens.
  - [ ] **Live**: render `@Preview` functions via `android preview render` (or inspect generated Roborazzi PNGs) in light mode, dark mode, and 1.3x font scale; confirm zero clipped text, airy block spacing, readable contrast, and TalkBack labels on every interactive node.
  - [ ] **Perf**: inspect `Canvas` draw cost and recomposition count for 10 `HabitHeatmapGrid` cards when wired in `PR-5` via `adb shell dumpsys gfxinfo app.mealsy.android framestats`; target under 4 ms per `Canvas` draw and zero janky frames (>16.6 ms).

---

## PR-5: Android data layer, Room cache, Plan screen, and bottom-nav tab (`android-plan-screen`)

- [ ] **Depends on**: `PR-2`, `PR-4`.
- [ ] **Review-gated**: operator verifies live interaction on Pixel 9 in light and dark themes before merge.
- [ ] **Files edited**:
  - `android/core/domain/src/main/kotlin/app/mealsy/domain/HabitModels.kt`
  - `android/core/data/src/main/kotlin/app/mealsy/data/api/MealsyApi.kt`
  - `android/core/data/src/main/kotlin/app/mealsy/data/api/HabitDtos.kt`
  - `android/core/data/src/main/kotlin/app/mealsy/data/repo/HabitsRepository.kt`
  - `android/core/data/src/main/kotlin/app/mealsy/data/local/HabitCacheDao.kt`
  - `android/app/src/main/java/app/mealsy/android/ui/plan/PlanScreen.kt`
  - `android/app/src/main/java/app/mealsy/android/ui/plan/PlanViewModel.kt`
  - `android/app/src/main/java/app/mealsy/android/ui/plan/HabitEditorSheet.kt`
  - `android/app/src/main/java/app/mealsy/android/ui/AppNav.kt`
  - `android/app/src/main/java/app/mealsy/android/ui/home/HomeScreen.kt` (add **My Meals** row so bottom pill holds **Home**, **Plan**, FAB, **Trends**, **Chat**)
  - `android/app/src/main/res/values/strings.xml`
  - `android/app/src/test/java/app/mealsy/android/ui/plan/**`
- [ ] **One change built**: wire `/habits/*` with Room stale-while-revalidate caching and optimistic binary check-offs, add the dedicated **Plan** bottom-nav icon inside `BottomNavPill` (`Home`, `Plan` | `OliveFab` | `Trends`, `Chat`), and ship **PlanScreen** (Variant A segmented **Today** and **Habits** tabs, recurrence picker in `+` editor sheet for daily/weekdays/alternate-day/custom-days/weekly/monthly/once, inline affirmations and fading check-in actions, and **Plan with Olli** button).
- [ ] **Result you see**: tapping the **Plan** icon in the bottom bar opens the cached schedule immediately with zero spinner, checking off a habit flips state in 0 ms, and the **Habits** tab shows breathing commit blocks, warm affirmations, and one-tap **Adjust with Olli** or **Pause habit** on fading habits.
- [ ] **Verification**:
  - [ ] **Unit**: `cd android && ./gradlew :core:domain:test :core:data:test :app:ktlintCheck :app:testDebugUnitTest :app:verifyRoborazziDebug` passes ViewModel optimistic toggle and rollback tests, pause/archive tests, Room cache tests, `AppNav` tab tests, and light/dark screen goldens.
  - [ ] **Live**: build `:app:assembleDebug` in an isolated worktree, install on Pixel 9 (`45300DLAQ0032X`) pointed at local backend + throwaway Docker Postgres, open **Plan** from the bottom nav pill, add an alternate-day habit and a daily habit, check off today, switch to **Habits** to confirm breathing blocks and rest-day dots, and verify light and dark themes via `adb exec-out screencap`.
  - [ ] **Perf**: capture `adb shell dumpsys gfxinfo app.mealsy.android reset` then scroll through 10 habit heatmap cards on Pixel 9; compare against Home screen scroll jank % on trunk; fail if janky frames exceed 5 percent or 95th-percentile frame time exceeds 16.6 ms.

---

## PR-6: Android unified `CoachAction` chat cards and handoffs (`android-chat-routine-card`)

- [ ] **Depends on**: `PR-3`, `PR-4`, `PR-5`.
- [ ] **Review-gated**: operator verifies end-to-end conversational routine creation on Pixel 9 before merge.
- [ ] **Files edited**:
  - `android/core/domain/src/main/kotlin/app/mealsy/domain/CoachAction.kt`
  - `android/app/src/main/java/app/mealsy/android/ui/chat/ChatViewModel.kt`
  - `android/app/src/main/java/app/mealsy/android/ui/chat/ChatSessionStore.kt`
  - `android/app/src/main/java/app/mealsy/android/ui/chat/ChatScreen.kt`
  - `android/app/src/main/java/app/mealsy/android/ui/AppNav.kt`
  - `android/app/src/test/java/app/mealsy/android/ui/chat/ChatScreenGoldenTest.kt`
  - `android/app/src/test/java/app/mealsy/android/ui/chat/ChatSessionStoreTest.kt`
- [ ] **One change built**: add a forward-compatible `CoachAction` wire parser (unknown `kind` degrades gracefully to no-op) into `ChatSessionStore`, render `RoutineSummaryCard` inline below Olli's reply with **Open Plan** (navigates to the **Plan** tab and refreshes `HabitsRepository`) and **Undo** (archives created habits or reverts check-offs), and wire both **Plan with Olli** and a fading habit's **Adjust with Olli** action to open Chat with context ready.
- [ ] **Result you see**: tapping **Plan with Olli** or **Adjust with Olli**, describing daily, alternate-day, weekly, or monthly habits in chat, seeing Olli save them with an inline card, tapping **Open Plan**, and seeing every habit and its breathing commit grid immediately live.
- [ ] **Verification**:
  - [ ] **Unit**: `cd android && ./gradlew :app:ktlintCheck :app:testDebugUnitTest :app:verifyRoborazziDebug` passes `CoachAction` parsing (including unknown future `kind`), Undo rollback, and light/dark chat goldens.
  - [ ] **Live**: on Pixel 9 (`45300DLAQ0032X`) against local backend + throwaway Docker Postgres, tap **Plan with Olli**, send "Create a routine: drink water daily at 7am, walk every other day, workout 3 times a week, and review goals on the 1st of each month", verify the inline routine card renders in Chat with the exact frequencies, tap **Open Plan**, verify all four appear with matching schedules, and test tapping **Adjust with Olli** on a fading habit.
  - [ ] **Perf**: measure chat screen scroll frame time with inline `RoutineSummaryCard` present via `adb shell dumpsys gfxinfo app.mealsy.android`; compare against Chat screen on trunk; fail if 95th-percentile frame time regresses by more than 2 ms or exceeds 16.6 ms.
