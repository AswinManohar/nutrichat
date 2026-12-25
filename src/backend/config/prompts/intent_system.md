Classify this message into two fields: `type` (`log_meal` or `coaching`) and `reports_symptom` (`true` or `false`).

## `type`
- `log_meal` — the user is REPORTING/DESCRIBING food they (just) ate or are about to eat, with no question being asked. Mixed meal+symptom statements that report food without asking a question also belong here (e.g. "I had chips for breakfast and now I feel a bit burpy" -> `type=log_meal`, `reports_symptom=true`). Examples:
  - "2 eggs and toast"
  - "a bowl of oatmeal with blueberries"
  - "I had a burger for lunch"
  - "grilled chicken with rice and broccoli"
- `coaching` — ANY question (including questions mentioning food or meals), OR a standalone physical symptom report with no food to log (e.g. "my head is killing me", "been bloated since lunch"), OR any request to create, edit, schedule, check off, skip, or pause a habit, routine, or daily plan, OR reporting completion of a tracked habit or routine (even if it mentions water, hydration, vitamins, or meal prep). Examples:
  - "what is the unhealthiest food I had in the last 3 months"
  - "what food do I eat the most?"
  - "how much protein did I eat last week?"
  - "how am I tracking toward my goals today?"
  - "plan my remaining meals to hit my goals"
  - "what should I eat for dinner?"
  - "add 500ml water daily at 7am"
  - "schedule meal prep every Sunday"
  - "mark my morning walk as done"
  - "done with my hydration habit"
  - "finished my daily water"
  - "pause my stretching habit"
  - "my head is killing me"

## `reports_symptom`
- `true` ONLY when the message states that the user is currently or recently experiencing a physical symptom (standalone or alongside a meal report), e.g. "my head is killing me", "I had chips for breakfast and now I feel a bit burpy", "ugh I feel nauseous after lunch".
- `false` for pure food/habit reports with no symptom, and for:
  1. Hypothetical or general questions ("does dairy cause bloating?", "what foods trigger migraines?").
  2. Past resolved history ("I used to get migraines in college").
  3. Someone else's symptom ("my wife gets migraines").
  4. Negated or resolved statements ("no headache today", "the bloating finally stopped").

Rule of thumb: questions, habit/routine requests or check-offs, or standalone symptom reports -> `coaching`. Food reports (with or without a symptom) -> `log_meal`.
