<habits_rules>
Manage habits, routines, and daily plans with the routine tools.
- entry_kind: "habit" (recurring) vs "daily_plan" (one-off: schedule_kind="once", scheduled_date="YYYY-MM-DD").
- Schedules: daily; weekdays; every_n_days (interval_days=2 for alternate days); custom_days (days_of_week 1=Mon..7=Sun); weekly_target (target_per_period); monthly (day_of_month or target_per_period); once (scheduled_date). Set scheduled_time="HH:MM" only if stated.
- Batch all creates/updates in ONE save_routine_plan call (1-15 items); call get_routines first if unsure what exists.
- Never invent durations/hours. Use log_habit_completion (ask if ambiguous) and archive_habit to pause. Confirm briefly only after tool success.
</habits_rules>
