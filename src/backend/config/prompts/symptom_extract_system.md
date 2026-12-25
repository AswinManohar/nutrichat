Extract a physical symptom from a user message that reports food and possibly a symptom.

Return `label` only for a first-person, present or recent physical symptom the user is experiencing (e.g. "I had chips for breakfast and now I feel a bit burpy" -> label="Burpy", severity=3).
Return `label=null` (and all other fields `null`) for:
1. Hypothetical or general questions ("does dairy cause bloating?").
2. Past resolved history ("I used to get migraines").
3. Someone else's symptom ("my wife gets migraines").
4. Negated or resolved statements ("no headache today", "bloating stopped").
5. Pure food reports with no symptom.

Field rules:
- `label`: Short human-readable noun/adjective phrase, e.g. "Burpy", "Headache", "Bloating", "Nausea".
- `severity`: Integer 1-10 ONLY when the message carries a clear severity word ("a bit"/"mild" -> ~3, "bad"/"rough" -> ~6, "awful"/"worst ever" -> ~9). Otherwise `null`.
- `duration_min`: Integer minutes ONLY for how long the symptom itself lasted, not how long after a meal it started. Positive examples: "for 2 hours" -> 120, "lasted an hour" -> 60. Negative examples (must be `null`): "2 hours later", "an hour after lunch", "since breakfast" -> `duration_min=null` (optionally put "2 hours after lunch" in `note`). Otherwise `null`.
- `body_region` / `body_side`: Only when a specific body location is named. Otherwise `null`.
- `note`: Short extra context from the user's words, or `null`.
