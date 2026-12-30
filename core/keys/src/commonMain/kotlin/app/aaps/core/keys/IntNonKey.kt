package app.aaps.core.keys

import app.aaps.core.keys.interfaces.IntNonPreferenceKey

@Suppress("SpellCheckingInspection")
enum class IntNonKey(
    override val key: String,
    override val defaultValue: Int,
) : IntNonPreferenceKey {

    AimiLunchMinutes("aimi_mode_lunch_duration", 60),
    AimiDinnerMinutes("aimi_mode_dinner_duration", 60),
    AimiBreakfastMinutes("aimi_mode_bfast_duration", 60),
    AimiHighCarbMinutes("aimi_mode_hc_duration", 90),

    ObjectivesManualEnacts("ObjectivesmanualEnacts", 0),
    TddCycleOffset("tdd_cycle_offset", 0)
}