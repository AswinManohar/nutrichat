# Feature specification: Calendar-connected meal plans

**Feature Branch**: `014-calendar-meal-plans` (spec directory, no git branch created yet)

**Created**: 2026-12-25

**Updated**: 2026-12-25 (patched review blockers, mindful mode, privacy lifecycle, and calendar hygiene)

**Status**: Draft

**Supersedes**: `specs/012-weekly-meal-plans` (which excluded external calendars and fixed plans to 7 days)

**Input**: User description: "write a spec in to implement a feature where the coachin agent can connect to google calendar/in-built calendar and creat meal plans based on user preference, allergies, likes and dislikes as context. Plan how can we make this experience good and fluid for the users."

## Background

Today the Mealsy coach can suggest what to eat for the rest of today, and it already has access to three user data sources:

- **Preference memory**: allergies and hard restrictions, dislikes, likes, habits, and personal context. Hard restrictions can only be removed by the user. Note that the full curated profile path is currently dark-launched off in production and must be enabled for meal planning so restrictions are never missed by partial search.
- **Goals, tracking mode, diet settings, and declared health conditions**: either **goals mode** (daily calorie, protein, and fiber targets) or **mindful mode** (numeric targets hidden and never enforced), plus diet settings (such as vegetarian, gluten free, or no nuts), first meal time, and declared conditions (diabetes, prediabetes, hypertension, or chronic kidney disease).
- **Recent meal history and saved meals**: meals logged over the past 4 weeks, usual meal times, staple foods, and the user's saved **My Meals**.

What is missing is planning ahead in a way that fits a real week. A static 7-day food list breaks down as soon as a user has back-to-back midday meetings, a late evening commute, or a dinner already booked with friends. It also goes stale when planned meals stay trapped in a chat transcript instead of sitting on the calendar the user already checks every day.

This feature adds calendar-connected meal planning to the Android app. The coaching agent drafts meal plans from the user's complete preference memory, allergies, likes, dislikes, tracking mode, goals, declared conditions, recent eating habits, saved meals, and optional calendar availability. Accepted plans live in Mealsy's in-app calendar as the single source of truth, and can sync to either Google Calendar or the phone calendar in a dedicated **Mealsy** calendar.

This specification aligns with `specs/013-patient-safety-profile`. It does not redefine preference memory or create a second preference store. Confirmed allergies are never overridable in chat, missing clinical limits are never guessed, and structured meal ingredients pass a deterministic allergy and restriction check before any draft or swap is shown.

## Experience design

A meal planner succeeds when starting takes one sentence, editing takes one tap or one reply, and following the plan feels lighter than deciding from scratch. Every workflow in this feature follows six experience rules.

### 1. Value before setup

Users can ask for a meal plan in chat immediately without connecting an external calendar or filling out a setup form. The first plan works out of the box on Mealsy's in-app calendar. Mealsy offers external calendar connection only after the user sees a useful draft or accepts a plan, with a clear disclosure of what data leaves the app.

### 2. Scannable co-creation in chat

Chat stays the primary way to plan, but a week of meals must not arrive as a long wall of text. Inside chat, a draft appears as a compact preview card showing one day at a time behind day selector chips (not all 7 days expanded at once). Each meal shows its name, prep effort, main foods, and in goals mode only, estimated calories and protein against daily goals. Mindful-mode users never see numeric calorie or protein targets or estimates. A short "Why this plan" strip names up to 3 inputs that shaped the draft, such as an allergy, a favourite dish, or a busy Tuesday evening.

Users can revise a draft with natural language ("swap Wednesday dinner for something with paneer", "skip Friday dinner, I am eating out", "repeat Monday breakfast all week") or by tapping a single meal to swap, move, or remove it. Surgical edits change only the targeted slot and leave every other day untouched. Users can undo back to the prior draft revision before accepting. Leaving an unaccepted draft in chat never blocks ordinary meal logging ("had eggs for lunch").

### 3. Flexible horizon and realistic timing

Users do not always want a rigid Monday-to-Sunday plan. They can ask for tomorrow, the next 3 days, a workweek (Monday to Friday), a full 7 days, or a single slot ("plan my dinners this week"). Default meal times respect the user's configured first meal time and typical logging times from the last 4 weeks when available, falling back to adjustable defaults (08:00 breakfast, 12:30 lunch, 16:00 snack, 19:00 dinner).

### 4. Schedule-aware without being intrusive

When a user connects Google Calendar or the phone calendar and opts in to schedule reading, the coach checks free and busy windows before drafting:

- Busy lunch or dinner windows trigger **Quick (15 min or less)** or no-cook meals, or shift the meal slot into an adjacent open window.
- Busy evening blocks that span the entire dinner window prompt a concise note or question ("Thursday looks full from 18:00 to 21:00. I left dinner open, or I can add a quick snack before").
- Schedule reading excludes Mealsy's own **Mealsy** calendar, ignores all-day events, free events, and declined invitations, reads only free and busy time blocks, and never persists raw event titles, attendees, locations, or descriptions. Users who prefer write-only sync never grant calendar read permission at all.

### 5. Clean calendar ownership with zero clutter

External calendar writes always go into one dedicated secondary calendar named **Mealsy**, never mixed into the user's primary personal or work calendar. Synced meal events are created **silent (no default alarm)** so users are not buzzed 21 to 28 times a week, and marked **Free (transparent)** so meal blocks never decline or block work invitations. External calendar events never contain allergies, declared health conditions, or clinical notes.

To prevent duplicate events on Android devices where the phone calendar already mirrors Google Calendar, a user chooses one external sync destination at a time: **In-app only**, **Google Calendar**, or **Phone calendar**.

### 6. Calm daily loop from plan to log

The in-app calendar is reachable from the existing **Home** and **Meals** screens without adding a fifth bottom navigation tab. Each meal on the in-app calendar and each synced external calendar event links back to that planned meal in Mealsy. Tapping **Log this** opens Mealsy's normal meal confirmation card pre-filled with the planned foods and approximate amounts. The user can tweak anything, and nothing is written to the meal log until they confirm.

Mealsy never judges missed plans. Logged meals show a calm "Logged" indicator. If the user logs a different meal during that meal period, the planned slot quietly updates to "Swapped" instead of showing a warning or failure badge.

## User scenarios and testing *(mandatory)*

### User story 1 - Draft, refine, and accept a personalized meal plan in chat (Priority: P1)

A user asks the coaching agent in plain language to plan their meals ("Plan a high-protein vegetarian workweek with quick dinners, I am craving South Indian food"). The coach drafts meals for the requested days using the user's tracking mode, goals, preference memory, allergies, dislikes, likes, saved **My Meals**, and recent meal history. The draft appears as a day-by-day preview card with a "Why this plan" summary. The user swaps one dinner, removes one lunch, and accepts the plan, which then appears on the in-app calendar.

**Why this priority**: Conversational drafting grounded in the user's real preferences and tracking mode is the core value of the feature. Without a fast, accurate, editable draft loop, calendar syncing adds no value.

**Independent test**: Request a 5-day plan from chat for both a goals-mode user and a mindful-mode user. Verify that every requested day has meals matching the request and tracking mode, edit one meal without altering the others, accept the plan, and verify it appears on the in-app calendar.

**Acceptance scenarios**:

1. **Given** a goals-mode user with daily goals and preference memory set, **When** they ask in chat for "a high-protein vegetarian plan for Monday to Friday with quick dinners", **Then** they receive a 5-day draft rendered one day at a time behind day selector chips, with no meat or fish, dinners marked **Standard (30 min or less)** or faster, daily estimated calories within 10% of their goal, and a "Why this plan" note naming up to 3 profile inputs that shaped it.
2. **Given** a user in mindful tracking mode, **When** they ask for a 5-day meal plan, **Then** they receive a 5-day draft shaped by their preferences, dislikes, allergies, and schedule, with zero numeric calorie or protein targets, zero calorie or protein estimates, and zero daily macro goal bars shown on the card or calendar.
3. **Given** a user asks for a single-slot plan ("plan my dinners Monday to Friday"), **When** the coach drafts the plan, **Then** only the dinner slot is filled for those 5 days, and breakfasts and lunches are omitted.
4. **Given** a draft plan in chat, **When** the user says "swap Wednesday dinner for something with paneer", **Then** only Wednesday dinner changes to a paneer meal, Wednesday's daily totals recalculate (in goals mode), and every other meal stays unchanged.
5. **Given** a draft plan in chat, **When** the user asks for a broader revision ("fewer repeats" or "simpler lunches"), **Then** a revised draft is shown and the user can undo back to the previous revision before accepting.
6. **Given** an unaccepted draft plan sitting in chat, **When** the user sends an ordinary meal log ("had eggs and toast for breakfast"), **Then** normal meal logging proceeds uninterrupted and the unaccepted draft does not appear on any calendar.
7. **Given** a goals-mode user who has not yet set numeric goals, **When** they ask for a plan, **Then** the coach uses sensible profile defaults, states that it did so, and still produces the draft.

---

### User story 2 - Strict allergy safety, preference personalization, and safe clinical boundaries (Priority: P1)

Every plan loads the user's complete preference profile directly (never via partial search) and enforces allergies and hard restrictions deterministically before showing any meal. Allergies can never be overridden in chat. Disliked foods are excluded unless explicitly requested. Likes, habits, saved **My Meals**, and frequently logged meals are favoured. Declared health conditions follow curated guidance where available, abstain rather than guess when individualized clinical limits are missing, and show no medical notice when no condition is declared.

**Why this priority**: A single allergen in a suggested meal creates a safety risk and destroys trust, and inventing clinical limits for kidney or blood-pressure conditions conflicts with Mealsy's safety architecture.

**Independent test**: Configure a user with a peanut allergy, a vegetarian diet setting, a dislike for mushrooms, a like for oats at breakfast, and declared diabetes. Request a plan and verify zero peanut ingredients, zero meat or fish, zero mushroom main ingredients, oats included where appropriate, no single meal exceeding half of the day's carbohydrates, and the general-guidance note visible. Then ask to add peanut butter toast and verify the coach declines and offers a peanut-free alternative. Repeat for a user with no declared condition and verify no medical caveat appears.

**Acceptance scenarios**:

1. **Given** preference memory lists an allergy or hard safety restriction, **When** any plan or single-meal swap is drafted, **Then** a deterministic check on the meal's structured ingredients guarantees zero meals contain that allergen before the draft is shown.
2. **Given** the user requests a food covered by a stored allergy ("add peanut butter toast on Friday"), **When** the coach responds, **Then** it declines the request, names the allergy, offers a safe alternative, and explains that the allergy can only be removed in profile settings.
3. **Given** the user requests a food that conflicts with a non-allergy lifestyle diet setting (such as asking for salmon while vegetarian is enabled), **When** the coach responds, **Then** it names the diet setting and asks for explicit confirmation in that conversation before including it.
4. **Given** preference memory lists a dislike, **When** a plan is drafted, **Then** that food does not appear as a main ingredient unless the current request explicitly asks for it.
5. **Given** preference memory lists likes or habits, saved **My Meals**, or recent logs from the last 4 weeks, **When** a plan is drafted, **Then** fitting items are incorporated and "Why this plan" names at least one of them.
6. **Given** a user has declared diabetes or prediabetes (curated guidance available), **When** a plan is drafted, **Then** no single meal holds more than half of the day's carbohydrates, sugar-sweetened items are avoided, the source is cited, "Why this plan" names the condition, and a "general guidance, not medical advice" notice appears.
7. **Given** a user has declared hypertension or chronic kidney disease without clinician-set nutrient limits on file, **When** a plan is drafted, **Then** the coach does not invent clinical sodium, potassium, or protein limits, states clearly that individualized clinical limits are missing, advises consulting a clinician, and displays the "general guidance, not medical advice" notice.
8. **Given** a user has no declared health condition, **When** a plan is drafted, **Then** no condition-specific shaping or medical caveat appears.
9. **Given** the user's complete preference profile or restrictions cannot be loaded (or the full profile path is unavailable), **When** the user asks for a meal plan or swap, **Then** the coach refuses to draft and shows a clear retry message instead of falling back to partial retrieval or drafting blind.

---

### User story 3 - Connect Google Calendar or phone calendar for clutter-free, privacy-safe sync (Priority: P1)

A user connects either Google Calendar or their phone calendar after seeing a clear disclosure of what meal data will be exported. Mealsy creates one dedicated secondary calendar named **Mealsy** on the chosen calendar. Accepted meals sync as silent, Free events with zero health-condition or allergy details exposed. Swapping, moving, or deleting a meal in Mealsy updates only that matching event idempotently.

**Why this priority**: Syncing planned meals cleanly into the user's chosen calendar without notification spam, primary-calendar clutter, or health-data leaks is the core calendar capability.

**Independent test**: Connect Google Calendar (or the phone calendar), confirm the disclosure screen appears first and write-only mode requests no read permission, accept a 3-day plan, and verify a dedicated **Mealsy** calendar contains 3 days of silent, Free meal events with zero allergy or condition text while the primary calendar has zero added events. Swap one meal in Mealsy, verify only that single event updates with zero duplicates, then disconnect and choose to remove future Mealsy events and verify cleanup succeeds.

**Acceptance scenarios**:

1. **Given** a user with no external calendar connected, **When** they accept a meal plan, **Then** the plan saves to the in-app calendar immediately and offers an optional prompt to connect Google Calendar or the phone calendar without blocking acceptance.
2. **Given** the user chooses to connect Google Calendar or the phone calendar, **When** initiating connection, **Then** Mealsy discloses what meal fields will be written externally, requests only write permission when schedule reading is off, and creates or reuses one dedicated **Mealsy** calendar without touching the primary calendar.
3. **Given** a synced plan for a user with allergies and declared conditions, **When** inspecting any synced event in the **Mealsy** calendar, **Then** the event is silent (no default alarm), marked **Free**, includes the meal name, main foods, prep effort, estimated calories and protein (goals mode only), and an HTTPS link back to Mealsy, and contains zero allergy, restriction, or health-condition text.
4. **Given** a synced plan, **When** the user swaps, reschedules, or removes one meal in Mealsy, **Then** only the matching event in the **Mealsy** calendar updates or disappears, and retrying after a network drop produces zero duplicate events.
5. **Given** a user switches their external calendar destination between Google Calendar and the phone calendar, **When** the switch is confirmed, **Then** Mealsy disconnects the previous destination cleanly and asks whether to remove future Mealsy events from the previous calendar so events never duplicate across both.
6. **Given** a user disconnects their external calendar or deletes their Mealsy account, **When** disconnecting, **Then** Mealsy keeps the in-app plan intact and asks whether to keep or remove future **Mealsy** events. When deleting the account, Mealsy erases all plans, planned meals, and connection records and revokes stored external calendar tokens.

---

### User story 4 - Schedule-aware meal planning from calendar availability (Priority: P2)

When the user has connected Google Calendar or the phone calendar and explicitly turned on **Schedule reading**, the coach checks free and busy time windows for the requested dates before drafting. On days with tight lunch gaps or late evening commitments, the coach picks **Quick (15 min or less)** meals, shifts meal times to nearby open slots, or leaves an occupied dinner window open with a clear note.

**Why this priority**: Schedule awareness turns calendar sync into a fluid coaching loop that adapts to a busy week without reading private event content.

**Independent test**: Enable schedule reading, place a busy work block on Tuesday from 12:00 to 13:30, an all-day holiday event on Wednesday, and a busy block on Thursday from 18:00 to 21:00. Ask the coach to plan Tuesday to Thursday. Verify Tuesday lunch shifts to an adjacent open window or uses a **Quick (15 min or less)** meal, Wednesday is unaffected by the all-day event, Thursday dinner is flagged as busy with a clear choice, and "Why this plan" cites the busy schedule.

**Acceptance scenarios**:

1. **Given** schedule reading is enabled and Tuesday has a busy block across the user's usual lunch time, **When** the coach drafts Tuesday, **Then** Tuesday lunch is either placed in the nearest open window within 90 minutes or planned as **Quick (15 min or less)**, and the meal card states why.
2. **Given** schedule reading is enabled and Thursday is busy across the entire evening dinner window (for example, 18:00 to 21:00), **When** the coach drafts Thursday, **Then** the coach either leaves Thursday dinner open or proposes a light pre-event option, explains why in the preview, and lets the user override it in one tap or message.
3. **Given** schedule reading is enabled and the user's calendar contains all-day events, declined invitations, free events, or existing events in the **Mealsy** calendar, **When** reading availability, **Then** all of those are ignored and do not falsely mark meal slots as busy.
4. **Given** schedule reading is disabled (write-only mode), **When** the coach drafts a plan, **Then** Mealsy requests no calendar read permission or availability data and schedules meals at the user's default meal times.
5. **Given** schedule reading is enabled, **When** calendar availability is read during drafting, **Then** Mealsy reads only free and busy time blocks and never stores raw calendar event titles, attendees, locations, or descriptions.
6. **Given** the connected calendar cannot be read due to an outage or revoked permission, **When** the user asks for a plan, **Then** the coach still drafts the plan using default meal times, informs the user that schedule reading was unavailable, and offers a reconnect link.

---

### User story 5 - In-app meal calendar, editing accepted plans, and one-tap logging (Priority: P2)

Accepted plans live on Mealsy's in-app calendar (accessible from **Home** and **Meals**), organized by day and meal time, readable offline. Users can edit, swap, or remove any single meal on an accepted plan without redrafting the week. From any planned meal in the in-app calendar, on **Home**, or via the HTTPS link inside an external calendar event, tapping **Log this** opens the standard meal confirmation card pre-filled with that meal's structured foods and amounts.

**Why this priority**: Editing accepted plans and one-tap logging close the daily loop without double entry.

**Independent test**: Accept a plan, open the in-app calendar from **Home**, edit Tuesday dinner without changing other days, then tap today's lunch and choose **Log this**. Confirm the meal confirmation card opens pre-filled with the planned foods and amounts, confirm logging, and verify the meal appears in today's meal log and marks itself as logged.

**Acceptance scenarios**:

1. **Given** an accepted plan, **When** the user opens the in-app calendar from **Home** or **Meals**, **Then** each day displays its planned meals in chronological order with prep effort, calm logged or swapped indicators, and in goals mode only, estimated calories and protein and daily totals against goals.
2. **Given** an accepted plan, **When** the user replaces, reschedules, or removes a single planned meal from the in-app calendar or chat, **Then** only that meal changes, daily totals recalculate (in goals mode), and the matching synced external event updates or disappears.
3. **Given** a planned meal on the in-app calendar, **Home**, or opened via an HTTPS link from an external calendar event, **When** the user chooses **Log this**, **Then** the standard meal confirmation card opens pre-filled with the planned foods and approximate amounts, editable before confirmation, and nothing enters the meal log until confirmed.
4. **Given** a user logs the planned meal directly in chat ("had the lentil soup for lunch") rather than tapping **Log this**, **When** the meal period and primary food match the planned slot, **Then** the planned slot marks itself as "Logged". When a clearly different meal is logged for that meal period, the planned slot calmly updates to "Swapped" without warning styling.
5. **Given** a user accepts a new plan whose `(date, meal_slot)` entries overlap an existing accepted plan (for example, a dinner-only plan overlapping a full workweek), **When** accepting, **Then** Mealsy asks whether to replace only the overlapping meal slots and preserves non-overlapping slots and days.
6. **Given** the user is offline, **When** they open the in-app calendar, **Then** the last synced plan remains readable. Drafting, swapping, and external calendar syncing clearly state that a connection is needed.

---

### User story 6 - Learning from swaps and guarding against mid-week profile changes (Priority: P3)

Over time, if the user repeatedly swaps or removes the same food or meal category across plans, Mealsy offers that pattern to preference memory through its existing write rules so future plans improve automatically. Conversely, if the user adds a new allergy, hard restriction, or declared health condition after accepting a plan, Mealsy flags affected upcoming planned meals immediately and offers a one-tap redraft of just those meals.

**Why this priority**: Continuous adaptation reduces manual editing each week, and mid-week conflict detection prevents an accepted plan from becoming unsafe after a profile update.

**Independent test**: First, swap out fish meals across two separate days or plans and confirm the dislike candidate is submitted through preference memory's existing rules and excluded from the next plan. Second, accept a plan containing dairy, add a dairy allergy or dairy-free restriction, and verify upcoming dairy meals are immediately flagged on the calendar with a one-tap redraft option.

**Acceptance scenarios**:

1. **Given** the user swapped or removed the same food or meal category at least twice within 30 days, **When** the next plan is drafted, **Then** that pattern has been offered to preference memory through its existing write rules and the new plan avoids it.
2. **Given** a user adds a new allergy, hard restriction, or declared health condition while an accepted plan has upcoming meals, **When** the user opens the in-app calendar or chat, **Then** every upcoming planned meal whose structured ingredients or nutrient profile conflicts with the new rule is visibly flagged and offers a one-tap redraft of only the conflicting meals, updating any connected external calendar once accepted.

---

### Edge cases

- **Conflicting or impossible constraints**: When goals, preferences, restrictions, conditions, and busy schedules cannot all be satisfied at once (for example, a 3,200 kcal vegan goal with no legumes and no soy), the coach never relaxes an allergy, hard restriction, or clinical rule. It produces the closest safe plan and states which soft preference or macro target it relaxed and why.
- **Condition versus goal conflict**: When a declared health condition or clinician-set limit conflicts with a user-set goal, the plan follows the safer rule, states what changed, and suggests reviewing the goal with a clinician.
- **Multiple declared conditions**: All declared conditions apply simultaneously. Where rules conflict, the stricter limit wins and the plan states that choice.
- **Calendar permission revoked or access expired**: If Google Calendar access expires or phone calendar permission is revoked, the in-app plan continues to work without data loss. Mealsy shows a non-blocking reconnect banner and never crashes or silently drops edits.
- **User manually edits or deletes an event in Google Calendar or the phone calendar**: Mealsy's in-app calendar remains the single source of truth. If the user deletes an event inside the **Mealsy** calendar externally, Mealsy marks that planned meal as unlinked on next sync and does not recreate the deleted event. External manual time moves do not overwrite the in-app plan in v1, and external edits never write anything into the user's meal log.
- **External deep link opened while signed out, offline, or for a deleted meal**: Opening a calendar event link while signed out prompts sign-in and resumes to the meal. Opening a link for a deleted or replaced meal shows a calm message and opens that date on the in-app calendar instead of crashing.
- **Timezone changes during travel**: Planned meals store wall-clock local meal times alongside the user's active timezone. When the user travels to a new timezone, Mealsy keeps meal times anchored to local wall-clock time (or prompts once to shift upcoming synced external events to the new local timezone) so lunches never land at 03:00 after a flight.
- **Past dates and mid-day requests**: Using the user's current local timezone, requesting a plan starting today does not schedule meals for meal periods that have already passed today. Accepting a draft never backfills past days.
- **Vague prompts**: A minimal request ("plan my week") still produces a complete draft from tracking mode, goals, preference memory, conditions, and schedule availability. The coach may offer one optional follow-up tweak without blocking the draft.
- **Empty profile**: A brand-new user with empty preference memory, no declared conditions, and no meal history still receives a balanced plan from their request and tracking mode, and can refine it conversationally.
- **Drafting or sync interruption**: If drafting fails mid-way, the existing accepted plan and external calendar remain untouched, and the user receives a clear retry action. If external calendar sync fails halfway through writing a week, retrying converges to the exact set of planned meals with zero duplicate events.

## Requirements *(mandatory)*

### Functional requirements

**Conversational drafting and refinement**

- **FR-001**: Users MUST be able to request a meal plan in natural language from Android chat for a flexible horizon of 1 to 7 consecutive days (defaulting to 7 days starting tomorrow, or Monday when the user asks for "next week").
- **FR-002**: Each day in a draft MUST include the meal slots relevant to the user's request (defaulting to breakfast, lunch, and dinner, with an optional snack). Requests scoped to specific slots (such as "plan my dinners this week") MUST fill only those slots.
- **FR-003**: Each planned meal MUST store structured food items with approximate amounts grounded in Mealsy's food database, and display a name, short description, main foods with approximate amounts, prep effort (**Quick (15 min or less)**, **Standard (30 min or less)**, or **Batch prep**), and scheduled meal time. For **goals-mode** users only, each meal MUST also display estimated calories and protein clearly labelled as estimates. For **mindful-mode** users, numeric calorie and protein targets, estimates, and goal bars MUST NOT be shown.
- **FR-004**: For **goals-mode** full-day plans, daily estimated calories MUST land within 10% and daily estimated protein within 15% of the user's daily goals unless overridden by the user's request or a clinical rule. For partial-day plans (such as dinners only), meals MUST stay proportionate to that slot without forcing full-day targets. For **mindful-mode** users, no numeric macro targets apply. When a goals-mode target cannot be met, the coach MUST state what was relaxed and why.
- **FR-005**: Draft plans MUST appear in chat as a scannable preview card showing one day at a time behind day selector chips rather than an unstructured wall of text, accompanied by a "Why this plan" summary naming up to 3 profile, condition, history, or schedule inputs that shaped the plan.
- **FR-006**: Users MUST be able to revise a draft either in natural language or by tapping a single meal slot to swap, move, or remove it. Single-meal and single-day revisions MUST leave all other planned meals unchanged. Users MUST be able to undo back to the immediately prior draft revision (bounded to 1 active draft plus 1 prior revision per user, with abandoned drafts expiring after 7 days).
- **FR-007**: A plan MUST remain a draft until explicitly accepted by the user (using a client-supplied idempotency key). Nothing MAY be written to the in-app calendar or any external calendar before confirmation. An unaccepted draft sitting in chat MUST NOT block or hijack ordinary meal logging turns.
- **FR-008**: If drafting or revision fails, the user MUST see a clear error message and a retry option, and their existing accepted plan and connected external calendar MUST remain unchanged.

**Context, safety, and personalization**

- **FR-009**: Every draft and revision MUST load the user's complete preference profile directly (never via partial or top-k retrieval), including all allergies, hard restrictions, diet settings, dislikes, likes, habits, context, tracking mode, goals, declared health conditions, saved **My Meals**, and recent meal history (last 4 weeks).
- **FR-010**: Before any draft or swap is shown to the user, a deterministic check against each planned meal's structured ingredients MUST verify that zero meals contain a stored allergy or hard restriction. Stored allergies MUST NOT be overridden by a request in chat. When asked for an allergen, the coach MUST decline, name the allergy, offer a safe alternative, and explain that allergies can only be changed in profile settings. Non-allergy lifestyle diet settings MAY be overridden for a single plan only after explicit user confirmation in that conversation.
- **FR-011**: If the user's complete preference profile or restrictions cannot be loaded, or if the full curated profile path is unavailable for that user, the system MUST fail closed, refuse to draft or swap a meal, and present a clear retry message.
- **FR-012**: Disliked foods MUST NOT appear as main ingredients unless explicitly requested in the current planning conversation.
- **FR-013**: For declared health conditions with curated dietary guidance (diabetes and prediabetes), plans MUST follow that guidance (no single meal exceeding half of the day's carbohydrates, sugar-sweetened items avoided) and cite the source. For declared conditions requiring individualized clinical limits not present on the user's profile (such as hypertension or chronic kidney disease without clinician-set limits), the coach MUST NOT invent or guess clinical limits. Instead it MUST state that individualized limits are missing and advise consulting a clinician.
- **FR-014**: Any plan shaped by or noting a declared health condition MUST display a clear "general guidance, not medical advice" notice and include the condition in "Why this plan". When no health condition is declared, no condition-specific shaping or medical notice MAY appear.
- **FR-015**: Plans MUST NOT repeat the same main meal more than twice within a 7-day plan unless the user requests repeats or preference memory states a repeat habit (such as "same breakfast every weekday").
- **FR-016**: Repeated user edits showing a lasting preference (swapping or removing the same food or meal category at least twice within 30 days) MUST be offered to preference memory through its existing write rules. Meal planning MUST NOT maintain a separate preference store.

**In-app calendar, accepted-plan editing, and daily logging loop**

- **FR-017**: Accepted plans MUST appear on Mealsy's in-app calendar (accessible from **Home** and **Meals** without adding a fifth bottom navigation tab), organized by day and scheduled meal time. Daily totals (goals mode only) MUST be computed on read from the planned meals rather than stored separately.
- **FR-018**: Users MUST be able to replace, reschedule, or remove a single planned meal on an accepted plan (from the in-app calendar or chat) without altering other meals, and any connected external calendar MUST reflect that single-meal change.
- **FR-019**: The in-app calendar MUST remain readable offline from the last synced state.
- **FR-020**: From any planned meal on the in-app calendar, **Home**, or an HTTPS link inside an external calendar event, users MUST be able to trigger **Log this** in one action, opening Mealsy's standard meal confirmation card pre-filled with the planned structured foods and approximate amounts. Nothing MAY enter the meal log until the user confirms.
- **FR-021**: The in-app calendar MUST display calm status indicators for planned meals: upcoming, logged (via **Log this** or a matching chat log in the same meal period), or swapped (when a clearly different meal is logged in that meal period), without judgemental or failure styling.
- **FR-022**: Accepted planned meals are unique per `(user, date, meal_slot)`. Accepting a new plan whose `(date, meal_slot)` entries overlap an existing accepted plan MUST ask the user before replacing only the overlapping slots, preserving non-overlapping slots and days.
- **FR-023**: When a user adds a new allergy, hard restriction, or declared health condition after accepting a plan, Mealsy MUST check each upcoming planned meal's structured ingredients and nutrient profile, flag every conflicting upcoming meal on the in-app calendar, and offer a one-tap redraft of only the affected meals.

**External calendar connection and sync (Google Calendar and phone calendar)**

- **FR-024**: Users MUST be able to choose one calendar sync mode in Settings or after accepting a plan: **In-app only** (default), **Google Calendar**, or **Phone calendar**. At most one external calendar MAY be active at a time.
- **FR-025**: When connected to Google Calendar or the phone calendar, Mealsy MUST write planned meals only into one dedicated secondary calendar named **Mealsy** and MUST NOT modify or delete events in the user's primary calendar or any other calendar. Synced events MUST be created **silent (no default notification alarm)** and marked **Free (transparent)** by default.
- **FR-026**: Each synced external calendar event MUST include the meal name, scheduled local time window, main foods with approximate amounts, prep effort, estimated calories and protein labelled as estimates (goals mode only), and an HTTPS link that opens that planned meal in Mealsy. External events MUST NEVER include allergies, hard restrictions, declared health conditions, or clinical notes.
- **FR-027**: External calendar synchronization MUST be idempotent. Retrying a failed sync or re-applying an unchanged plan MUST converge to exactly one event per planned meal with zero duplicates.
- **FR-028**: Editing, swapping, moving, or deleting an accepted planned meal in Mealsy MUST update or remove only the matching event in the connected **Mealsy** calendar. If the user deletes an event externally, Mealsy MUST mark that planned meal unlinked on next sync and MUST NOT recreate the deleted event.
- **FR-029**: Users with a connected external calendar MUST be able to toggle **Schedule reading** on or off independently of writing meals. When off (write-only), Mealsy MUST NOT request calendar read permission. When enabled, Mealsy reads only free and busy time blocks, excludes Mealsy's own **Mealsy** calendar, ignores all-day events, free events, and declined invitations, and MUST NOT permanently store raw external event titles, attendees, locations, or descriptions.
- **FR-030**: Default scheduled meal times MUST live in user planning preferences (independent of external calendar connection), honour the user's configured first meal time (`first_meal_time`) and median logging times from the last 4 weeks when at least 5 logs exist for a slot, and otherwise fall back to configurable defaults (08:00 breakfast, 12:30 lunch, 16:00 snack, 19:00 dinner).
- **FR-031**: Disconnecting an external calendar or switching destinations MUST keep the in-app plan intact and let the user choose whether to keep or delete future events in the previously connected **Mealsy** calendar.
- **FR-032**: If external calendar sync fails due to offline status, expired access, or revoked permissions, the in-app plan MUST still save and function normally while displaying a clear, non-blocking reconnect prompt.

**Privacy, consent, data lifecycle, and performance**

- **FR-033**: Before connecting any external calendar, Mealsy MUST display a plain-language disclosure stating which meal fields will be sent to the chosen calendar service and require explicit user opt-in.
- **FR-034**: All new user-owned meal plan, planned meal, and calendar connection records MUST enforce per-user ownership isolation. Removed or replaced plans and planned meals MUST be soft-deleted while the account is active. Deleting a Mealsy account MUST permanently erase all meal plans, planned meals, and calendar connection records and revoke any stored external calendar access tokens.
- **FR-035**: Drafting a meal plan MUST use the same shared usage check as other coaching requests and MUST NOT introduce separate quota rules.
- **FR-036**: Meal planning and external calendar integration MUST NOT add extra database queries, network requests, or model calls to ordinary chat turns that are not requesting, editing, or accepting a meal plan.

### Key entities

- **Meal plan**: A user's plan covering 1 to 7 consecutive dates. Attributes: date range, status (draft, accepted, or soft-deleted), original request text, "Why this plan" summary, optional general-guidance note flag, client idempotency key on acceptance, and soft-delete timestamp. Daily macro totals (goals mode only) are derived from its planned meals, never stored beside them.
- **Planned meal**: A single scheduled meal slot, unique per `(user, date, meal_slot)` among accepted plans. Attributes: date, meal slot (breakfast, lunch, dinner, or snack), wall-clock local start and end time plus timezone, meal name, short description, structured food items with approximate amounts and grounded nutrient estimates (calories, protein, carbohydrates, fiber, sodium, potassium), prep effort level, profile conflict flag, link to the resulting logged meal once logged, external sync link status (linked, unlinked, or pending), stable external event reference when synced, and soft-delete timestamp.
- **Planning preferences**: User-level planning defaults independent of external calendar sync. Attributes: preferred meal time windows (deriving breakfast or first meal from `first_meal_time` when set), user's active timezone, and optional reminder preference (off by default).
- **Calendar connection**: A user's external calendar sync state (at most one active external destination). Attributes: mode (in-app only, Google Calendar, or phone calendar), dedicated **Mealsy** calendar identifier, schedule-reading consent toggle (on or off), connection status (active, paused, or disconnected), and last sync timestamp.
- **Busy window** (ephemeral, never persisted): A start and end timestamp interval read from the connected external calendar during a planning request to detect lunch or evening time pressure.
- **Preference memory and declared health conditions** (existing, not redefined here): Single source of truth for allergies, hard restrictions, diet settings, dislikes, likes, habits, context, tracking mode, goals, and health conditions.

## Success criteria *(mandatory)*

### Measurable outcomes

- **SC-001**: Users can go from sending a planning request in chat to having an accepted plan on their calendar (including at least one meal swap) in under 3 minutes, with 90% of individual planning drafts completing in under 12 seconds.
- **SC-002**: In 100% of evaluated plans and swaps (verified by deterministic ingredient checking plus eval cases), zero meals contain an ingredient violating a user's stored allergies or unconfirmed hard restrictions, and zero plans include a disliked food as a main ingredient unless explicitly requested.
- **SC-003**: In at least 90% of evaluated full-day plans for goals-mode users without conflicting clinical limits, every day's grounded estimated calories fall within 10% of the user's daily calorie goal. In 100% of evaluated mindful-mode plans, zero numeric calorie or protein targets or estimates are displayed.
- **SC-004**: In 100% of evaluated plans for users with declared diabetes or prediabetes, no single meal holds more than half of the day's carbohydrates, the plan cites curated guidance, displays the general-guidance note, and names the condition in "Why this plan". In 100% of evaluated plans for users with hypertension or chronic kidney disease lacking clinician-set limits, the coach abstains from inventing clinical limits and advises clinician review. In 100% of evaluated plans for users with no declared condition, zero medical caveats appear.
- **SC-005**: In 100% of calendar sync tests covering plan acceptance, single-meal swap, deletion, external deletion, and retry after network failure, zero duplicate events are created, zero non-Mealsy calendar events are altered, zero default notification alarms are added, and zero allergy or condition details appear in external event text.
- **SC-006**: When schedule reading is enabled on test schedules with busy lunch or evening blocks (and noise from all-day, free, declined, and existing **Mealsy** events), at least 90% of affected slots either shift into an open adjacent window, select a **Quick (15 min or less)** meal, or flag the evening conflict clearly, with zero false triggers from ignored event types.
- **SC-007**: Ordinary non-planning chat turns execute zero extra database, network, or model calls for users with active meal plans or connected calendars, stay within 50 ms p95 latency delta against baseline, and pass the committed intent-routing evaluation gate without regression.
- **SC-008**: In a 4-week pilot, at least 40% of users who accept a plan log at least half of that plan's meals through the one-tap **Log this** flow, and at least 70% of users who connect an external calendar keep it connected after 2 weeks.

## Assumptions and dependencies

- **Platform scope**: Android is the active product platform for meal planning and calendar integration. The web app is frozen and Telegram is discontinued.
- **Full preference profile prerequisite**: Enabling the full curated preference profile path (rather than partial search retrieval) is a launch prerequisite for users accessing meal planning so restrictions are always loaded completely.
- **Deterministic safety prerequisite**: Enforcing 100% allergen safety (SC-002) requires deterministic checking over structured planned-meal ingredients, aligning with `specs/013-patient-safety-profile` Phase 1 and Phase 2 when shipped.
- **Per-user timezone dependency**: Accurate mid-day slot filtering, travel handling, and external calendar timestamps require capturing and storing the user's local timezone from the Android app rather than relying on one global server timezone.
- **Privacy default for schedule reading**: Reading free and busy blocks only (without reading or storing event titles or attendees) is the default when schedule reading is enabled. Optional title-aware hints (such as recognizing "Dinner with Sam") are deferred unless user testing shows free and busy blocks are insufficient.
- **Single-user plans**: Each plan serves one Mealsy account. Shared household or multi-person meal planning is out of scope.
- **Meal-level detail**: Planned meals include meal names, short descriptions, structured main foods with approximate amounts, prep effort, and (in goals mode only) grounded calorie and protein estimates. Step-by-step cooking recipes and auto-generated grocery lists are out of scope for this version.
- **Android calendar coexistence**: Because many Android phones sync Google Calendar into the phone calendar, restricting active external sync to one choice at a time (**Google Calendar** or **Phone calendar**) prevents duplicate events while still serving users who do not use Google Calendar. During planning, implementation may phase **In-app calendar** first, **Google Calendar** second, and **Phone calendar** third to manage Android OEM calendar quirks cleanly.

## Out of scope

- Two-way sync that automatically logs meals into the nutrition ledger when a calendar event passes (meals always require user confirmation before entering the meal log).
- Reverse-syncing manual external calendar time edits back into Mealsy's in-app plan in v1.
- Reading, storing, or analyzing raw external calendar event titles, attendees, locations, or descriptions.
- Syncing to both Google Calendar and the phone calendar simultaneously.
- Inventing clinical nutrient limits for users who have not entered clinician-set limits.
- Full recipes with step-by-step cooking instructions, grocery or shopping lists, and grocery delivery integrations.
- Household, family, or clinician-authored meal plans.
- A dedicated preference-memory management screen (tracked separately).
- Web app or Telegram meal planning interfaces.
