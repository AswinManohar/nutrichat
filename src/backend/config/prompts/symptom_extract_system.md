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
- `duration_min`: Integer minutes only if stated (e.g. "for an hour" -> 60). Otherwise `null`.
- `body_region` / `body_side`: Only when a specific body location is named. Otherwise `null`.
- `note`: Short extra context from the user's words, or `null`.
