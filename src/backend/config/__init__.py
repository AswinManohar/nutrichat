"""Typed loader for the project tunables (prompts, models, thresholds).

All tunable values live in ``tunables.yaml`` next to this module — see the
comments there for what each value does and where it is used. Code accesses
them through :func:`get_tunables`, which validates the file against the
Pydantic models below so a typo'd key or wrong type fails loudly at import
time rather than silently mid-request.
"""

from __future__ import annotations

import os
from functools import lru_cache
from pathlib import Path

import yaml
from pydantic import BaseModel, ConfigDict, Field, model_validator

_DEFAULT_PATH = Path(__file__).parent / "tunables.yaml"
_PROMPTS_DIR = Path(__file__).parent / "prompts"


class ModelsConfig(BaseModel):
    extraction: str
    coaching: str
    embedding: str
    embedding_dim: int = Field(gt=0)
    meal_logging_retries: int = Field(ge=0)
    coaching_retries: int = Field(ge=0)

    model_config = ConfigDict(extra="forbid")


class TokenLimitsConfig(BaseModel):
    intent_classifier_max_output: int = Field(gt=0)
    extraction_thinking_budget: int = Field(ge=0)

    model_config = ConfigDict(extra="forbid")


class UsdaConfig(BaseModel):
    search_url: str
    data_types: str
    page_size: int = Field(gt=0)
    request_timeout_s: float = Field(gt=0)
    max_attempts: int = Field(ge=1)
    retry_backoff_s: float = Field(ge=0)
    cache_hit_confidence: float = Field(ge=0.0, le=1.0)
    low_confidence_flag_below: float = Field(ge=0.0, le=1.0)
    suggest_alternative_below: float = Field(ge=0.0, le=1.0)
    match_confidence_floor: float = Field(ge=0.0, le=1.0)
    llm_estimate_confidence: float = Field(ge=0.0, le=1.0)
    use_local_db: bool = True
    candidate_pool_size: int = Field(default=25, gt=0)
    max_candidates: int = Field(default=3, gt=0)

    model_config = ConfigDict(extra="forbid")


class RetrievalConfig(BaseModel):
    """Guideline passage retrieval thresholds (see tunables.yaml)."""

    guideline_min_score: float = Field(ge=0.0, le=1.0)
    guideline_top_k: int = Field(gt=0)

    model_config = ConfigDict(extra="forbid")


class MemoryConfig(BaseModel):
    new_fact_confidence: float = Field(ge=0.0, le=1.0)
    profile_max_facts: int = Field(gt=0)
    profile_max_chars: int = Field(gt=0)
    profile_max_tombstones: int = Field(ge=0)
    save_min_probability: float = Field(ge=0.0, le=1.0)
    save_unjudged: bool
    judge_timeout_s: float = Field(gt=0)
    staples_window_days: int = Field(gt=0)
    history_days: int = Field(gt=0)
    history_max_lines: int = Field(gt=0)
    history_api_max_rows: int = Field(gt=0)
    staples_min_count: int = Field(gt=0)
    staples_cache_ttl_s: int = Field(gt=0)
    weekly_habits_min_meals: int = Field(gt=0)
    weekly_habits_max_facts: int = Field(gt=0)
    coaching_history_turns: int = Field(gt=0)
    coaching_history_ttl_s: int = Field(gt=0)
    hard_accept_min_probability: float = Field(ge=0.0, le=1.0)
    hard_ask_min_probability: float = Field(ge=0.0, le=1.0)
    hard_judge_timeout_s: float = Field(gt=0)
    readback_text: str = Field(min_length=1)
    retire_readback_text: str = Field(min_length=1)
    noted_text: str = Field(min_length=1)
    readback_confirm_text: str = Field(min_length=1)
    readback_reject_text: str = Field(min_length=1)
    retire_confirm_text: str = Field(min_length=1)
    retire_keep_text: str = Field(min_length=1)
    recipe_withheld_text: str = Field(min_length=1)
    card_waiting_text: str = Field(min_length=1)
    readback_still_waiting_text: str = Field(min_length=1)
    readback_confirm_max_words: int = Field(gt=0)
    readback_confirm_excluded_words: list[str]
    readback_correction_min_words: int = Field(gt=0)

    model_config = ConfigDict(extra="forbid")

    @model_validator(mode="after")
    def _bands_are_ordered(self) -> MemoryConfig:
        if self.hard_ask_min_probability > self.hard_accept_min_probability:
            raise ValueError("hard_ask_min_probability must not exceed accept")
        return self


class JunkConfig(BaseModel):
    sugar_density_g: float = Field(ge=0)
    sat_fat_density_g: float = Field(ge=0)
    fiber_floor_g: float = Field(ge=0)

    model_config = ConfigDict(extra="forbid")


class SummariesConfig(BaseModel):
    veg_day_fiber_threshold_g: float = Field(ge=0)
    weak_spot_ratio: float = Field(ge=0.0, le=1.0)
    missed_meal_min_days: int = Field(ge=0)

    model_config = ConfigDict(extra="forbid")


class DayConfig(BaseModel):
    """Defines the rolling 'nutrition day' boundary for daily totals."""

    timezone: str = Field(min_length=1)
    reset_hour: int = Field(ge=0, le=23)

    model_config = ConfigDict(extra="forbid")


class MicronutrientConfig(BaseModel):
    usda_name: str
    unit: str

    model_config = ConfigDict(extra="forbid")


class NutrientCheckupConfig(BaseModel):
    """USDA nutrient map + trend threshold + RDA baseline for the Check-up."""

    micronutrients: dict[str, MicronutrientConfig]
    flat_threshold_pct: float = Field(ge=0.0, le=1.0)
    rda: dict[str, float]

    model_config = ConfigDict(extra="forbid")


class UpperLimitEntry(BaseModel):
    """One Tolerable Upper Intake Level for a Mindful Eating safety alert."""

    usda_name: str
    unit: str
    ul: float = Field(gt=0)
    source: str
    url: str

    model_config = ConfigDict(extra="forbid")


class RoutingConfig(BaseModel):
    """Keyword lists for replies to a pending meal card (meal_logging/meals.py)."""

    confirm_keywords: list[str]
    reject_keywords: list[str]
    new_meal_leadins: list[str]
    new_meal_exclusions: list[str]

    model_config = ConfigDict(extra="forbid")


class GlideConfig(BaseModel):
    """Fastino GLiDE judgments; see agent/glide.py and agent/routing/system_one.py."""

    base_url: str = Field(min_length=1)
    model: str
    intent_min_probability: float = Field(ge=0.5, le=1.0)
    log_offer_min_probability: float = Field(ge=0.0, le=1.0)
    log_offer_text: str = Field(min_length=1)
    request_timeout_s: float = Field(gt=0)
    warm_up_timeout_s: float = Field(gt=0)

    model_config = ConfigDict(extra="forbid")


class MealWarningTexts(BaseModel):
    """Templates for the meal-logging check (safety/meal_check.py)."""

    intro: str = Field(min_length=1)
    allergen: str = Field(min_length=1)
    interaction: str = Field(min_length=1)
    food_exclusion: str = Field(min_length=1)
    diet_setting: str = Field(min_length=1)
    nutrient_limit: str = Field(min_length=1)
    interaction_ceiling: str = Field(min_length=1)
    unknown: str = Field(min_length=1)
    unavailable: str = Field(min_length=1)

    model_config = ConfigDict(extra="forbid")


class SafetyConfig(BaseModel):
    """Patient safety profile limits and fixed texts (see tunables.yaml)."""

    hard_profile_max_entries: int = Field(gt=0)
    max_recipe_attempts: int = Field(ge=1)
    plan_sample_rate: float = Field(ge=0.0, le=1.0)
    reply_guard_min_probability: float = Field(ge=0.0, le=1.0)
    reply_guard_fallback_text: str = Field(min_length=1)
    reply_guard_max_phrases: int = Field(gt=0)
    reply_judge_timeout_s: float = Field(gt=0)
    reply_guard_negations: list[str] = Field(min_length=1)
    mass_balance_min_g: float = Field(gt=0, le=100)
    profile_unavailable_text: str = Field(min_length=1)
    no_suitable_meal_text: str = Field(min_length=1)
    food_db_unavailable_text: str = Field(min_length=1)
    clinical_dir: str = Field(min_length=1)
    meal_warnings: MealWarningTexts
    escalation_retry_seconds: list[int] = Field(min_length=1)
    escalation_webhook_timeout_s: float = Field(gt=0)

    model_config = ConfigDict(extra="forbid")


class PromptsConfig(BaseModel):
    """System prompts, one per field.

    Each field's text lives in ``prompts/<field_name>.md`` beside this module
    (not in tunables.yaml). The loader reads those files and validates that
    exactly these keys are present, so a missing or misnamed ``.md`` file
    fails loudly at import time. Edit a prompt by editing its ``.md`` file.
    """

    extraction_system: str
    image_classify_system: str
    correction_system: str
    intent_system: str
    query_parse_system: str
    recipe_generation_system: str
    coaching_response_system: str
    coaching_role_and_tone: str
    coaching_hard_constraints: str
    coaching_profile_rules: str
    profile_curator_system: str
    profile_curator_hard_system: str
    log_habits_system: str
    nutrition_estimate_system: str
    decompose_system: str
    replace_ingredient_system: str
    log_reply_system: str

    model_config = ConfigDict(extra="forbid")


class CheckpointsConfig(BaseModel):
    """Lifetime of LangGraph meal-card threads (see db/checkpointer.py)."""

    idle_ttl_hours: int = Field(gt=0)

    model_config = ConfigDict(extra="forbid")


class FeaturesConfig(BaseModel):
    auto_decompose_enabled: bool = True

    model_config = ConfigDict(extra="forbid")


class Tunables(BaseModel):
    """Validated view of tunables.yaml."""

    models: ModelsConfig
    token_limits: TokenLimitsConfig
    usda: UsdaConfig
    retrieval: RetrievalConfig
    junk: JunkConfig
    memory: MemoryConfig
    summaries: SummariesConfig
    day: DayConfig
    nutrient_checkup: NutrientCheckupConfig
    checkpoints: CheckpointsConfig
    routing: RoutingConfig
    glide: GlideConfig
    safety: SafetyConfig
    prompts: PromptsConfig
    features: FeaturesConfig
    upper_limits: dict[str, UpperLimitEntry]

    model_config = ConfigDict(extra="forbid")


def _load_prompts(prompts_dir: Path) -> dict[str, str]:
    """Read every ``<key>.md`` prompt file from ``prompts_dir``.

    The filename stem becomes the prompt key, mirroring the fields on
    :class:`PromptsConfig`. The file's full text (including its trailing
    newline) is the prompt — there is no frontmatter or post-processing.

    Args:
        prompts_dir: Directory holding the per-prompt Markdown files.

    Returns:
        Mapping of prompt key to prompt text.

    Raises:
        FileNotFoundError: If ``prompts_dir`` does not exist.
    """
    if not prompts_dir.is_dir():
        raise FileNotFoundError(f"Prompts directory not found: {prompts_dir}")
    return {
        path.stem: path.read_text(encoding="utf-8")
        for path in sorted(prompts_dir.glob("*.md"))
    }


@lru_cache(maxsize=1)
def get_tunables() -> Tunables:
    """Load and validate the tunables file (cached for the process lifetime).

    Non-prompt tunables come from ``tunables.yaml`` beside this module (set
    the NUTRICHAT_TUNABLES_PATH env var to load an alternative file). Prompts
    are loaded separately from the ``prompts/`` directory next to that file —
    one ``.md`` file per prompt — and merged in under the ``prompts`` key
    before validation.

    Returns:
        Validated Tunables instance.

    Raises:
        FileNotFoundError: If the tunables file or prompts directory is
            missing.
        pydantic.ValidationError: If the file has missing/unknown keys or
            values of the wrong type, or a prompt ``.md`` file is missing.
    """
    path = Path(os.environ.get("NUTRICHAT_TUNABLES_PATH", _DEFAULT_PATH))
    with path.open(encoding="utf-8") as fh:
        raw = yaml.safe_load(fh)
    prompts_dir = path.parent / "prompts"
    if not prompts_dir.is_dir():
        prompts_dir = _PROMPTS_DIR
    raw["prompts"] = _load_prompts(prompts_dir)
    return Tunables.model_validate(raw)


__all__ = ["RetrievalConfig", "Tunables", "UpperLimitEntry", "get_tunables"]
