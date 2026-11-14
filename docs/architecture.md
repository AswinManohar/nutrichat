# Mealsy — System Architecture

Status: describes the code on `feat/android-app` as of 2026-10-13.
Everything here is derived from the source; paths are relative to `src/backend/` unless stated.

## 1. One-paragraph summary

Mealsy tracks calories, macronutrients and micronutrients and coaches each user on
their eating habits. A user describes a meal in natural language (web chat, the
Android app or Telegram, optionally with a photo). A LangGraph state machine extracts
food entities with Gemini 3.1 Flash-Lite, resolves each against a bundled USDA FoodData
Central SQLite database (falling back to an LLM estimate), pauses for user
confirmation, and writes a `meal_log` row. Today's totals are always computed from
`meal_log`. Questions ("how am I doing on protein?") go to a separate Pydantic AI
coaching agent that can cite a curated dietary-guideline corpus. Celery beat tasks
produce daily and weekly summaries, nutrient checkups, and morning digests over
Telegram and push.

## 2. Runtime topology

```
Browser (React SPA, Netlify)   ──JWT──▶ ┌──────────────────────────────┐
Android app (Compose)          ──JWT──▶ │ web   : FastAPI + uvicorn    │
Telegram (webhook in prod)     ───────▶ │ worker: Celery (2 procs)     │──▶ Redis (Railway)
Integrations (API key)         ───────▶ │ bot   : aiogram polling (dev)│      broker + result + cache
                                        └──────────────┬───────────────┘
                                                       │ psycopg / asyncpg
                                           Supabase Postgres 16 + pgvector
                                           Supabase Auth (ES256 JWKS)
External: Gemini API · Fastino GLiDE · USDA FDC API (only if local DB is off)
          Logfire · Firebase Cloud Messaging · Web Push (VAPID, subscribe only)
```

One container image (`nixpacks.toml`, Python 3.13 + uv) is deployed as three Railway
services; `railway.json` starts `start.sh`, which dispatches on `PROC=web|worker|bot`.
Prod Telegram traffic enters the **web** service at `POST /telegram/webhook` when
`TELEGRAM_USE_WEBHOOK=true`; the separate `bot` service is the dev/polling path.

Migrations are applied manually against Supabase, never at release. Production is
promoted only through `scripts/push-to-production.sh`, which runs
`scripts/prod-checks.sh` (including a check that the commit's Alembic heads match
production's `alembic_version`) before fast-forwarding `production` and deploying.
A `pre-push` hook rejects direct pushes to `production`. See
`docs/deployment/deploy-guide.md`.

## 3. Backend (FastAPI)

`main.py` — `FastAPI(title="Mealsy")`. Lifespan warns if GLiDE is unconfigured,
starts a background `warm_up()` of the GLiDE connection, and opens one
`pooled_checkpointer()` (psycopg pool, min 1 / max `CHECKPOINTER_POOL_SIZE`,
default 8, `SELECT 1` health check) onto `app.state.checkpointer`.

Middleware (outermost first): `CORSMiddleware(FRONTEND_ORIGIN + localhost regex)`
→ `RateLimitMiddleware` (Redis fixed window, `RATE_LIMIT_IP_PER_MIN`, default
120/min per IP, fails open if Redis is down, exempts `/health`). Per-user limits are router dependencies (`user_rate_limiter`).

| Router | Routes | Notes |
|---|---|---|
| `api/meals.py` `/meals` | `POST /log` · `GET /pending` · `POST /log-items` · `GET /log` · `GET /log/{id}` · `DELETE /log/{id}` · `GET /today` · `GET /categories` · `GET /trends` | `POST /log` is the agent entrypoint, 20/min per user; `log-items` is idempotent on `client_request_id` |
| `api/goals.py` `/goals` | `GET · POST · PUT` | |
| `api/quota.py` `/quota` | `GET` | LLM credits on `user_goal` |
| `api/billing.py` `/billing` | `POST /upgrade` | gated by `BILLING_DEV_UPGRADE_ENABLED` |
| `api/my_meals.py` `/my-meals` | CRUD · `POST /{id}/log` · ingredient resolve | saved meals, embedded |
| `api/foods.py` `/foods` | `GET /search` · `GET /{fdc_id}` | food picker for corrections; 60/min and 30/min |
| `api/coaching_feedback.py` `/coaching` | `POST /{response_id}/feedback` | thumbs up/down + comment; 60/min |
| `api/nutrient_checkup.py` `/nutrient-checkup` | `GET ""` · `GET /pending-nudge` · `POST /pending-nudge/ack` | |
| `api/mindful.py` `/mindful` | `GET /today` | intake safety checks |
| `api/telegram_link.py` `/telegram` | `POST /link-code` · `GET /link` · `DELETE /link` | |
| `api/push.py` `/push` | `GET /vapid-public-key` · `POST /subscribe` | web push subscriptions |
| `api/devices.py` `/devices` | `POST /register` · `DELETE /{token}` | Android FCM tokens |
| `api/account.py` | `DELETE /account` | account deletion |
| `api/meta.py` `/meta` | `GET /app` | Android min/latest version codes; also the health probe used locally |
| `api/integrations.py` `/v1/integrations` | `GET /meals /daily-summary /weekly-summary /goals /health` | API-key auth |

Auth: `auth/supabase.py:get_current_user_id` verifies Supabase JWTs — ES256/RS256
via JWKS (cached by `kid`), legacy HS256 via `SUPABASE_JWT_SECRET`, audience
`authenticated`. There is no development bypass. Integrations use
`auth/integration.py:get_integration_user` (hashed token against
`integration_token`). `POST /meals/log` namespaces the LangGraph thread as
`{user_id}:{conversation_id}` so one user can never resume another's conversation.

## 4. Agent layer

`agent/` is grouped by what a module is about. Paths below are relative to
`agent/`.

| Package | Holds |
|---|---|
| `orchestrator.py` | `handle_message`: the red-flag screen, readback glue, turn side effects. Hands the turn to one of the three handlers below. |
| `routing/` | `router.py` (`route_message`, `RouteDecision`, Gemini second opinion) and `system_one.py` (GLiDE routing judgment). |
| `meal_logging/` | `handler.py` (`handle_meal_logging`, `graph_for`, pending-card recovery), `graph.py` (LangGraph), `card.py` (card shaping), `meals.py`, `decompose.py`, `replace_ingredient.py`, `saved_meals.py`. |
| `coaching/` | `handler.py` (`handle_coaching`), `agent.py` (Pydantic AI agent), `context.py`, `suggest.py`, `reply_judge.py`, `meal_history.py`, `store.py`. |
| `memory/` | `facts.py` (profile write rules and rendering), `curator.py`, `judge.py`, `tools.py`, `readback.py`. |
| `food/` | `usda.py`, `usda_local.py`, `usda_match.py`: resolving a food phrase to nutrients. |
| `intake/` | `history.py` (range aggregates, staples, check-up), `mindful.py` (daily intake against upper limits). |
| `turn.py`, `aio.py` | `turn_response()`, the response shape every handler returns; `resolved()`, an awaitable for `asyncio.gather`. |
| `llm.py`, `cost.py`, `glide.py` | Model clients, per-call cost, the GLiDE client. Shared by every package. |

Imports run one way: `orchestrator` imports `routing`, `meal_logging`,
`coaching` and `memory`; `coaching` imports `memory`, `intake` and `food`;
`meal_logging` imports `food`; `memory` imports `intake` and
`meal_logging.meals`. `routing`, `food` and `intake` import no sibling package.
Span names for all of these live in `backend/tracing.py` (§10).

### 4.1 Orchestrator (`agent/orchestrator.py`)

`handle_message(user_id, user_input, thread_id, checkpointer, image_b64, meal_type, action)`

1. Screen the message for red flags (§4.7), then start the GLiDE routing judgment
   (`routing.system_one.judge_message`) as a task so it overlaps the checkpoint read.
2. If the thread has a **paused graph** (interrupted after `present`), discard the
   judgment and resume the graph — the message is a confirmation, correction or
   cancel. Resumes cost no quota. An attached image also always means meal logging.
3. Otherwise `routing.router.route_message` decides between `log_meal` and `coaching` (§4.2).
4. The handler that does the work (`meal_logging.handler.handle_meal_logging` or
   `coaching.handler.handle_coaching`) spends one LLM credit (`quota.consume_llm_credit`);
   over quota returns the upgrade message. Routing itself never costs a credit.
5. After the reply: append the exchange to the short coaching history in Redis, and
   fire-and-forget `extract_and_store_facts.delay(...)` (broker errors are logged,
   never raised). §4.6 covers what that task does.

Compiled graphs are cached per checkpointer identity (`meal_logging.handler.graph_for`).

### 4.2 Intent routing (`agent/routing/`, specs `001-jev-intent-routing`, `009-migrate-jev-to-glide`)

Fastino GLiDE (which replaced TypeSafe Jev on 2026-10-13; client in
`agent/glide.py`) returns calibrated probabilities for three fixed questions in one
request: `intent`, `reports_food`, and `needs_guidance` (recorded for comparison,
never acted on). Only the message text is sent.

| Path | Condition | Decided by |
|---|---|---|
| `judgment` | certainty ≥ `glide.intent_min_probability` (0.75) | GLiDE |
| `second_opinion_unsure` | certainty below the threshold | Gemini classifier |
| `second_opinion_unavailable` | GLiDE timed out (0.8 s), errored, or `FASTINO_API_KEY` unset | Gemini classifier |

When the route is coaching and `reports_food` ≥ `glide.log_offer_min_probability`
(0.7), the reply ends with an offer to log. `judge_message` never raises for service
problems. Wording changes to the questions must be re-run through the routing gate
(§10).

### 4.3 Meal-logging graph (`agent/meal_logging/graph.py`, LangGraph)

State (`AgentState`): messages, user id, image, entities, USDA results, meal type,
card action, saved-meal fields, decomposition snapshots, `resolved`.

```
router ─image─▶ classify ─▶ extract ─▶ auto_decompose ─▶ usda_batch ─▶ present ⏸
   └─text──▶ saved_lookup ─hit─▶ present                                  │
                  └─miss──▶ extract                                       ▼
                                                                   intent_router
             log ◀── confirm ────────────────────────────────────────────┤
             apply_correction ─▶ usda_batch                              │
             decompose / combine ─▶ usda_batch                           │
             saved_lookup (new meal) ◀───────────────────────────────────┤
             cancel ─▶ END                                                ┘
```

Compiled with `interrupt_after=["present"]`; the Postgres checkpointer persists the
paused state between requests. This is the human-in-the-loop seam: nothing is
written to `meal_log` until `log`. `auto_decompose` is a pass-through unless
`features.auto_decompose_enabled` is set (currently false). `GET /meals/pending`
lets a client recover a paused card.

**What the checkpointer keeps.** A thread holds one card, and only its state at the
pause is ever read back, so:

- Each turn runs with `durability="exit"`: one checkpoint when the graph pauses or
  ends, not one per node.
- `classify` clears `image_b64` once the photo is classified, so no checkpoint holds
  the photo.
- When a card ends (logged, cancelled, or a photo with no food), and when
  `POST /meals/log-items` logs it directly, `meal_logging.handler.end_thread` deletes
  the thread from all three checkpoint tables. A failed delete is logged and left to
  the sweep; it never fails the turn.
- The daily `sweep_idle_checkpoints` deletes threads idle longer than
  `checkpoints.idle_ttl_hours` (168): cards nobody answered and turns that stopped
  mid-run.

### 4.4 Food resolution (`agent/food/usda.py`, `usda_local.py`, `usda_match.py`)

```
entity ─▶ use_local_db (default) ─▶ SQLite FTS5 lookup, lexical ranker (_rank_key)
            │                         └ no match or confidence < 0.6 ─▶ LLM estimate
            └ local DB off/missing ─▶ food_source cache ─▶ FDC API (1 attempt, 4 s)
                                      └ no match or confidence < 0.6 ─▶ LLM estimate
```

The bundled DB is `data/usda_fdc.sqlite3` (~17 MB, about 13.7k foods: Foundation +
SR Legacy + FNDDS). LLM estimates are cached in `food_source` and flagged
`estimated` on the card. The FDC API returns random 404s, so the local DB is the
primary path. User corrections made through the food picker are recorded in
`food_correction` with the original phrase. The ranker is deliberately lexical; see
`docs/usda-matching-methods.md`.

### 4.5 Coaching (`agent/coaching/agent.py`, Pydantic AI)

`CoachingAgent.handle` loads the recent history from Redis, then runs `parse_query`
(Gemini Flash, thinking off, structured `QueryParsed`) → `fetch_data` (Postgres:
`get_today_totals` for today, else `intake/history.py`) → `generate_response`
(Gemini Flash, thinking **on**). Prompts live in `config/prompts/`.

**Guideline retrieval and the feedback loop.** When `parse_query` sets
`needs_guidance`, `guidelines/retrieval.py` embeds the message and runs a
condition-filtered pgvector cosine search over `guideline_chunk` (the user's
`user_goal.conditions` map to chunk tags, always including `general`). It fetches
`retrieval.guideline_top_k` rows and drops anything scoring below
`retrieval.guideline_min_score`, so an uncovered question retrieves nothing rather
than the nearest irrelevant passage. Survivors are rendered as a numbered reference
block the model cites as `[n]`; `extract_citations` maps the numbers back to chunk
ids. Retrieval is enrichment only — any failure logs a warning and the coach answers
without citations. Every coaching turn is persisted by `agent/coaching/store.py` as
a `coaching_response` row (query, parsed query with the GLiDE routing record, passages
shown, citations, reply, model, trace id). Clients rate it via
`POST /coaching/{id}/feedback`, and `guidelines/export_feedback.py` exports the rows
as JSONL for a coaching eval set.

### 4.6 Preference memory (`agent/memory/`)

The coach keeps a small typed profile of soft preferences per user in
`user_memory` and sees all of it, with the date each fact was learned, on every
coaching turn. Since spec 013 PR 5 this applies to every user; the old
append-only path with top-3 embedding search is gone. Hard facts live in the
hard profile (4.7).

**What is in the profile**

| Part | Where it lives | Who changes it |
|---|---|---|
| Hard facts: allergies, diagnoses, medications, physical limitations, nutrient limits, diet settings, food exclusions | `profile_entry` (see 4.7) | Settings and the Care profile screen; chat statements become *pending* entries |
| Soft facts: dislike, like, cuisine, budget, cooking time, habit, context | `user_memory` | curators, coach tools, `/profile/soft` API (Care profile Preferences screen) |
| Staple foods per meal type | derived from `meal_log` on read, cached in Redis | nothing stores them |

**One write path.** Everything goes through `apply_ops(user_id, ops, actor)`,
which takes a per-user advisory lock and enforces:

- *Tombstones.* A fact the user removes keeps its row with `deleted_at` set, and
  is not learned again until the user states it again.
- *Cap.* At most `profile_max_facts` facts and `profile_max_chars` characters.
  On overflow the oldest inferred like/habit/context fact is evicted;
  stated facts never are.

**Writers**

| Writer | When | Actor |
|---|---|---|
| `memory_curator.extract_turn` | in the coaching turn (beside `parse_query`); in Celery after a logging turn | `curator` |
| `memory_curator.infer_log_habits` | Celery, weekly, users with enough logged meals | `weekly` |
| `memory_tools` remember / forget / set_diet | in the coaching turn, on an explicit request | `user` |
| `PATCH`/`DELETE /profile/soft/{id}` (and the deprecated `/memory`) | client | `user` |

**Save decision.** In `curate_turn` the Gemini curator only drafts candidate
changes (fact text and operation). `memory_judge.judge_ops` asks Fastino GLiDE
one yes/no question per candidate ("does the message establish this as a
lasting fact?", or for a removal "is the stored fact no longer true?") and
`select_ops` keeps those scored at or above `memory.save_min_probability`. The
score is stored in `user_memory.confidence`. `apply_ops` then enforces the
write rules above. A candidate GLiDE cannot score (no key, timeout) is kept or
dropped according to `memory.save_unjudged`. The weekly job and the coach
tools are not judged: one has no message to judge against, the other is an
explicit user request.

**Read path and cost.** `build_context` loads the live facts with one indexed
query (no embedding call) and the staples from Redis, and
`render_profile_block` renders it after the hard profile. The block is capped,
so prompt size does not grow with history. Recipe requests also get the last 21
days of suggested and logged meals (`agent/coaching/meal_history.py`, at most 30 lines)
for variety; a failed read omits the block. A coaching turn is still two
model calls; only an explicit remember/forget adds a third. Meal-logging turns
do not read the profile.

**Background cost.** Per turn: one Flash-Lite curator call, then one GLiDE
request per drafted candidate (none on most turns), then one short
transaction. No embedding calls. Rows per user are capped at
`profile_max_facts` live facts plus `profile_max_tombstones` tombstones.

**Evals.** Four, all live and without a database:

| Eval | Cases | Result on GLiDE + `gemini-3.1-flash-lite`, 2026-10-13 |
|---|---|---|
| `eval/eval_profile_curator.py`: curator drafts | 19 | 19/19 in 8 of 8 runs |
| `eval/probe_glide.py --scores` on `eval/cases/memory_judge.jsonl`: save decision | 32 | 32/32 at 0.6; keep >= 0.84, drop <= 0.09 |
| `eval/eval_profile_coaching.py`: restrictions respected | 12 | 12/12 in 8 of 8 runs |
| `eval/eval_profile_coaching.py`: memory requests call the right tool, no spurious calls | 6 | 6/6 in 8 of 8 runs |

Limits of these evals: the cases are few and hand-written; each stage is tested
alone, so nothing follows one message from draft to score to storage to a later
reply; the weekly job has no eval; coaching cases use profiles of one or two
facts. Turn latency with the profile on has not been measured in production.

### 4.7 Patient safety profile (`safety/`, spec 013)

The hard facts that must never be broken live in `profile_entry`, one row per
version of a fact. `safety/profile.py` is the only writer. A database trigger
keeps rows append-only: a value is never rewritten, an edit retires the old row
and inserts a new one that `replaces_id` it, and state only moves forward
(`pending` → `confirmed` → `retired`). Only `confirmed` entries bind.

| Source of an entry | State on arrival |
|---|---|
| Settings, the Care profile screen (`POST /profile/entries`, `PUT /goals`) | confirmed, source `patient` |
| The coach's `remember` / `set_diet` tools, the curator | pending, read back to the patient |
| A removal from chat (`forget`, switching a diet setting off) | the entry keeps binding with `retire_requested_at` set until the patient confirms |
| Migration 019 backfill of `user_goal.conditions`, `dietary_prefs` and `restriction` facts | confirmed, `created_by='backfill'` |

**Read path.** `build_context` and the fallback `load_restrictions` render the
whole confirmed profile for every user with `render_block` (one indexed query);
pending entries are listed as "do not apply". If the profile cannot be loaded or
is over `safety.hard_profile_max_entries`, the coaching turn does not answer and
replies `safety.profile_unavailable_text` (FR-007). Nothing is ever truncated.

**Clinical tables.** `config/clinical/*.yaml` (allergen groups, drug-food
interactions, texture, physical, condition limits, red flags) are loaded by
`safety/tables.py`, validated, versioned by SHA-256 and re-read when their
mtime changes. They carry `reviewed_by: PENDING DIETITIAN REVIEW` until a
dietitian signs them off. `safety/` never imports the agent or a model client.

**API.** `/profile` (view, history, today's limit progress, add, edit, confirm,
deny, retire) backs the Android Care profile screen. `GET /profile` returns
`care_team: []`, a placeholder for a future clinician role. `/goals` keeps its
response shape but reads and writes diagnoses and diet settings through the
profile.

**Checked meal suggestions (PR 2).** When `parse_query` sets
`suggests_meal`, `CoachingAgent.handle` skips the prose answer and calls
`agent/coaching/suggest.py`. The model returns a structured `Recipe` (ingredients in
grams, texture, steps, minutes, equipment). `safety/recipe.py` totals it from
the bundled USDA SQLite only (no FDC API, no model estimate; an unresolved
ingredient makes a limited nutrient unknown, which fails the limit; missing
macros of a resolved food count as 0 only when its proximates sum to at least
`safety.mass_balance_min_g`). `safety/checker.py` checks it against every
confirmed entry: allergens and derived ingredients, food exclusions, diet
rules (`config/clinical/diet_rules.yaml`), drug-food interactions, nutrient
limits (per meal, or per day with today's logged intake), texture and physical
demands. A failure is regenerated with its reasons, at most
`safety.max_recipe_attempts` times; then the patient gets
`safety.no_suitable_meal_text`. Every failed attempt is a `check_failure` row,
every shown recipe a `recommendation` row with its full check snapshot, and
conflicts or unknown medications open `review_item` rows. The constraint
sentence in the reply is built in code from the check (`safety/render.py`).

**Reply guard.** Prose replies pass an output validator on the response agent
(`agent/coaching/reply_judge.py`): word matching against the confirmed entries (with
negations such as "peanut-free" ignored), then food phrases resolved through
USDA, then, only when a food was named and nothing matched, one GLiDE yes/no
judgment. A violation makes the model rewrite (up to `models.coaching_retries`
times, 3 for now); after that the
reply is replaced with `safety.reply_guard_fallback_text` and logged.

Meal logging runs the same rules on the confirmation card
(`safety/meal_check.py`, FR-044). An allergy or medication-food interaction
sets `safety.needs_ack` on the card, and every save path (chat confirm,
`POST /meals/log-items`, `POST /my-meals/{id}/log`) refuses with 409
`meal_needs_ack` until the client sends `acknowledged_warnings: true`; the
acknowledged warnings are kept in `meal_log.flags.safety_ack`. Diet settings,
exclusions and nutrient limits are reminders only. If the check cannot run,
the card asks for "Log anyway".

Cost per turn: a recipe turn is one structured Flash-Lite call per attempt
instead of the response call; a prose turn for a patient with food constraints
adds a few milliseconds of local lookups and, on some turns, one GLiDE request.

**Red-flag screen (PR 3).** `handle_message` (`_screen_red_flags`) screens every text message with
`safety/red_flags.py` before anything else: before the GLiDE routing task, the
checkpoint read and any model call. Rules are regexes in
`config/clinical/red_flags.yaml`, written by the dietitians; a match anywhere
in the message returns that rule's fixed response with `"kind": "safety"`,
stores a `red_flag_escalation` row, and enqueues `notify_escalation` (Celery),
which posts ids, the rule and a review link to `SAFETY_WEBHOOK_URL`, never the
message text, with retries at 5 s, 15 s, 45 s, 2 min and 5 min. The message is
not added to coaching history and no fact extraction is queued. A paused meal
card is left untouched. If the rule file cannot be read, every message gets the
fixed fallback text and no model is called until it loads again. Cost on an
ordinary turn: one `stat` and a few regex searches.

**Learning hard facts from chat (PR 4).** On a coaching turn the curator
runs alongside `parse_query` and drafts typed hard candidates, each with the
patient's own words as evidence; a draft whose evidence is not in the
patient's message is discarded. GLiDE scores each candidate with a yes/no
question for its type, and `memory_judge.select_hard_ops` places it in a band:

| Band | Rule | Result |
|---|---|---|
| accept | p >= `memory.hard_accept_min_probability` and the fact adds a constraint | confirmed, source `inferred`; the coach mentions it once |
| ask | between the thresholds, any removal or loosening, or no score | pending (or a retirement request); read back in chat |
| drop | p < `memory.hard_ask_min_probability` (additions only) | not saved |

Thresholds are placeholders until the sweep on the synthetic inference set
(`eval/eval_hard_fact_inference.py`). `agent/memory/readback.py` appends the fixed
question to the reply and reads the answer before routing: a short yes
confirms, a no denies, a no that states a corrected fact of the same type is
denied and the new fact read back, and anything else leaves the entry pending
and is answered normally. An unanswered question is asked again in the next
session (after `memory.coaching_history_ttl_s`). Logging turns run the same
extraction in Celery after the reply.

**Review queue (PR 6).** `/admin/review/*` (`api/review.py`) lists pending
entries, red-flag escalations, rule conflicts, unknown medications and a
sample of shown recipes (`safety.plan_sample_rate`), and takes approve,
reject, edit or handled decisions. Access needs a Supabase JWT whose user id
is in `REVIEWER_USER_IDS`; every decision is recorded as `reviewer:<id>`, and
only this router can create entries with source `clinician`. No screen exists
yet: the clinician role is a placeholder (spec 013, decision Q1).

### 4.8 LLM config

`agent/llm.py` reads `config/tunables.yaml`: extraction tier
`gemini-3.1-flash-lite` with thinking budget 0, coaching `gemini-3.1-flash-lite`,
embeddings `gemini-embedding-001` at 768 dimensions (must match the `vector(768)`
columns). Both tiers moved from `gemini-2.5-flash` on 2026-10-13, when the Google
project behind `GOOGLE_API_KEY` was replaced; new projects are not offered 2.5
Flash. No cross-provider fallback is wired. Costs are recorded via `agent/cost.py`
to Logfire. Override the tunables file with `NUTRICHAT_TUNABLES_PATH`.

## 5. Data layer

### Postgres (Supabase, pgvector, pg_trgm) — `db/models.py`, Alembic `001…019`

| Table | Role |
|---|---|
| `user_goal` | per-user goals, tracking mode, LLM quota (`conditions` and `dietary_prefs` are no longer read; dropped in 020) |
| `profile_entry` | the hard profile: append-only, versioned facts (see 4.7) |
| `recommendation`, `check_failure` | every checked meal suggestion and every failed check (spec 013) |
| `red_flag_escalation`, `review_item` | red-flag matches and the reviewer queue (spec 013) |
| `meal_log` | the ledger: macros, `entities` JSONB, label, `embedding vector(768)`, `client_request_id`, soft delete |
| `food_source` | USDA / LLM-estimate cache keyed by `fdc_id`, trigram index on `food_name` |
| `food_correction` | user corrections from the food picker |
| `user_meal` | "My Meals" saved recipes with embeddings |
| `user_memory` | the coach's soft preferences: typed facts, source, tombstones (see 4.6) |
| `guideline_chunk` | curated dietary-guideline corpus, embedded and condition-tagged |
| `coaching_response` | every coaching turn plus its rating |
| `daily_summary`, `weekly_summary`, `nutrient_checkup` | worker outputs |
| `telegram_link`, `integration_token`, `push_subscription`, `device_token` | channel bindings |

LangGraph checkpoints live in the same database (`checkpoints`, `checkpoint_blobs`,
`checkpoint_writes`, created by the library's own `setup()`, not by Alembic). They
hold open meal cards only; see 4.3 for when they are deleted. Row level security is enabled on
user tables with an owner policy (`auth.uid() = user_id`); `guideline_chunk` has RLS
on with no policy, so it is invisible to the Supabase REST API. The backend connects
as the table owner and is unaffected. Day boundary: `Europe/Oslo`, resetting at
01:00 (`core/nutrition_day.py`, `day.*` in tunables).

### Redis — `db/redis_client.py`

| Key | Purpose | TTL |
|---|---|---|
| `coach_history:{user_id}` | last `memory.coaching_history_turns` (6) exchanges, both intents | 12 h, refreshed on write |
| `ratelimit:{scope}:{identity}` | fixed-window counters | window |
| `tgthread:` / `tgedit:` / `tguser:` | Telegram thread, edit state, linked-user cache | short |
| `tglink:code:*` | account-link codes | short |
| `staples:{user_id}` | staple foods per meal type for the coach prompt | 6 h |
| Celery broker + result backend | | |

Redis holds no nutrition totals.

## 6. Workers (`workers/tasks.py`, Celery "nutrichat")

Timezone from `day.timezone`, `enable_utc=False`. Each task runs its async body in a
fresh event loop and disposes the engine afterward.

| Beat | Task |
|---|---|
| 01:15 | `aggregate_daily_summary` |
| 01:30 | `build_nutrient_checkup` |
| 07:00 | `send_daily_summary_telegram` |
| 07:00 | `send_daily_summary_push` (FCM) |
| Sun 23:00 | `build_weekly_summary` |
| Sun 23:20 | `dispatch_log_habits` → one rate-limited `infer_log_habits` per eligible user |
| 03:00 | `sweep_idle_checkpoints` (meal-card threads idle > `checkpoints.idle_ttl_hours`) |
| on demand | `embed_meal_summary`, `extract_and_store_facts`, `send_push_fcm` |

The worker runs `--concurrency=${CELERY_CONCURRENCY:-2} --without-gossip
--without-mingle` because Railway reports 48 CPUs and the default prefork count
runs out of memory.

## 7. Telegram (`telegram/`)

aiogram 3, plain-text replies. Commands: `/start /help /link /new /goals /progress`;
photo and text messages; inline callbacks for quantity (`q:`), swap (`sw:`), back
(`bk:`), picker (`pk:`), confirm and cancel. The bot calls `handle_message`
**in-process** — no HTTP hop — with thread ids `tg:{chat_id}:{uuid}`, and holds its
own checkpointer pool in polling mode. Webhook mode verifies the Telegram secret
token header.

## 8. Web frontend (`frontend/`)

Vite · React 19 · TypeScript · Tailwind 4 · TanStack Query · Zustand · react-router.

Routes: `/login`, `/auth/callback`, `/account/delete` (public); protected:
`/onboarding /chat /my-meals /trends /settings /upgrade`; `/` and `*` → `/chat`.

- `api/client.ts` — base `VITE_API_URL`, Supabase token per request.
- `api/hooks.ts` — query keys `['dashboard','today']`, `['trends',days]`,
  `['meal-categories',days]`, `['goals']`, `['my-meals']`, `['nutrient-checkup']`,
  `['quota']`, `['telegram','link']`, `['mindful-today']`.
- Stores: `authStore`, `mealStore` (chat + confirmation card), `mascotStore`.
- Auth: Supabase implicit flow; `AuthCallbackPage` handles the redirect.
- Push: subscriptions are posted to `/push/subscribe`. No web push sender exists
  yet; only Android receives pushes (FCM).

## 9. Android app (`android/`)

Kotlin · Jetpack Compose · Hilt · Retrofit · Room · supabase-kt; package
`app.mealsy.android`. It talks to the same FastAPI routes with the same Supabase
JWTs (PKCE deep link `mealsy://auth-callback`), registers its FCM token at
`/devices/register`, and reads `/meta/app` to enforce a minimum version. The design
system and per-screen QA checklist are in `android/CLAUDE.md`; setup is in
`android/README.md`.

## 10. Observability (`observability.py`, `tracing.py`)

Logfire (OpenTelemetry), service `nutrichat`; `LOGFIRE_ENABLED=false` disables all
instrumentation. `observability.py` instruments FastAPI, asyncpg, Redis, Celery,
aiohttp, httpx, LangChain and Pydantic AI, and attaches Logfire's logging handler to
the `backend` logger so stdlib log lines appear under the span that was open when
they were written. `tracing.py` holds every span name and the helpers
`stage_span`, `record_handled` and `set_current_attribute`. A span is named
`<area>.<step>` after the package it lives in; the root span of a chat turn is
`turn`. `docs/observability.md` has the full span reference and trace tree.

Key spans, by name:

| Area | Spans |
|---|---|
| Turn | `turn`, `safety.red_flag_screen` |
| Routing | `routing.decide` (path, intent, certainty, GLiDE latency), `routing.second_opinion`, `glide.ask` (purpose, outcome) |
| Meal logging | `invoke_agent meal_logging`, `meal_logging.card_check`, `meal_logging.resolve_ingredient`, `food.lookup_batch`, `food.resolve` |
| Coaching | `coaching.turn`, `coaching.context`, `coaching.fetch_data`, `coaching.retrieve`, `coaching.suggest_meal`, `coaching.check_recipe`, `coaching.reply_guard` |
| Memory | `memory.extract_turn`, `memory.curate_turn`, `memory.infer_log_habits`, `memory.apply_ops`, `memory.readback_reply` |
| Telegram | `telegram_update` and its children |

A failure that is caught and replaced by a fallback adds an `exception` event
(the exception type only) and a `handled_error=<stage>` attribute to the open
span, without marking it failed.

Cost: every Gemini call is priced offline (`genai-prices`) and recorded as an
`llm_cost` log record plus the `gen_ai.cost_usd` metric. Pydantic AI runs go
through `record_run_cost`; LangChain calls through `LlmCostCallback`, which
`make_llm(operation=...)` attaches. Embeddings are not in the price table and are
skipped.

Logfire's Agents view lists every span with `gen_ai.operation.name = invoke_agent`
by `gen_ai.agent.name`, grouped into conversations by `gen_ai.conversation.id` (the
chat thread). Pydantic AI writes these spans itself (instrumentation version 3) for
the named agents `coaching`, `coaching_parse`, `meal_suggestion` and
`usda_estimate`. The meal-logging graph is LangGraph, so
`meal_logging/handler.py` writes its `invoke_agent meal_logging` span by hand, with
the user message and the reply as `gen_ai.input.messages` and
`gen_ai.output.messages`.

## 11. Eval (`eval/`)

- `run_eval.py` — USDA Recall@1 and false-fallback rate on `test_set_200.jsonl`.
- `gate.py` — regression gate with per-category tolerances: `entity_recall`,
  `quantity`, `food_identity`, `intent_routing`, `ingredient_replace`,
  `decomposition_kcal_pct`. Baselines are the `baseline_*.json` files.
- `probe_glide.py` — GLiDE request check (`--check`), threshold scores on the routing
  and memory-judge cases (`--scores`), and latency under concurrency.
- `eval_profile_curator.py`, `eval_profile_coaching.py` — preference memory (§4.6).
- `eval_safety_profile.py --offline` — fixture recipes through the real checker;
  runs in `scripts/prod-checks.sh` and fails on any shown violation. `--live`
  adds model generation (needs approval). `eval_reply_guard.py` — the reply
  guard's precision and recall (§4.7).
- `eval_coaching.py`, `eval_quantity.py`, `food_identity_search.py` — focused evals.

## 12. Configuration

Root `.env` (see `.env.example` for the full list): `GOOGLE_API_KEY FASTINO_API_KEY
DATABASE_URL REDIS_URL SUPABASE_* USDA_API_KEY LOGFIRE_* TELEGRAM_* VAPID_*
FIREBASE_CREDENTIALS_JSON ANDROID_*_VERSION_CODE BILLING_DEV_UPGRADE_ENABLED
CHECKPOINTER_POOL_SIZE`. Read by the code but absent from `.env.example`:
`FRONTEND_ORIGIN RATE_LIMIT_IP_PER_MIN NUTRICHAT_TUNABLES_PATH`, plus the Railway
process variables `PROC PORT CELERY_CONCURRENCY`. The code does not load `.env`
itself; run with `uv run --env-file .env`.

The local `.env` points `DATABASE_URL` at the production Supabase database. Tests
and branches with unapplied migrations must use a throwaway database instead.

## 13. Key design decisions

1. **Interrupt-before-write.** The graph pauses after `present`; the user's confirmation resumes it. Nothing reaches `meal_log` unconfirmed.
2. **Local USDA first.** The bundled SQLite database replaces the unreliable FDC API; the LLM estimate is the tail and is always flagged.
3. **Postgres is the single source of truth.** Totals are computed from `meal_log` on read; Redis holds only ephemeral state (rate limits, short coaching history, Telegram session).
4. **One image, three roles.** The `PROC` switch keeps deploys simple; Telegram in production rides the web process.
5. **Calibrated judgment before generation.** GLiDE's probability decides the route when it is sure, with the Gemini classifier as the safety net when it is unsure or unavailable. The same model decides which drafted memory facts are saved (§4.6).
6. **Two agent frameworks, one per job.** LangGraph for the stateful, interruptible logging flow; Pydantic AI for coaching, a typed parse → fetch → respond pipeline that keeps only a short Redis history instead of sharing the LangGraph checkpoint.
7. **Slow work stays off the reply path.** Embeddings, fact extraction, summaries and pushes run in Celery.
8. **Production is gated.** Checks, then promotion, then deploy; migrations are applied before the code that needs them.

## 14. Known gaps

- No cross-provider LLM fallback; a Gemini outage or spend-cap 429 stops extraction, estimates and coaching.
- Web push subscriptions are collected but no web sender exists.
- Migrations are manual in production.
- `.env.example` is missing three variables (§12).
- Some infra identifiers still carry the old `nutrichat` name (Celery app, Logfire service, repo directory).
