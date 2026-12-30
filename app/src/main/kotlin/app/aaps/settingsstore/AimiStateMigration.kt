package app.aaps.settingsstore

import androidx.datastore.core.DataMigration
import app.aaps.core.keys.AimiSosState
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.BooleanNonKey
import app.aaps.core.keys.IntNonKey
import app.aaps.core.keys.LongNonKey
import app.aaps.core.keys.StringKey
import app.aaps.core.keys.StringNonKey
import java.io.File

/**
 * Older fork builds kept writing selected entries to XML after the general DataStore move.
 * Read them once, in the same encrypted transaction as the original migration.
 * The old files are left untouched. A later logout or reset must not replay them.
 */
internal class AimiStateMigration(
    private val marker: File,
    private val defaults: () -> Map<String, *>,
    private val reset: Boolean = false,
    private val named: (String) -> Map<String, *>
) : DataMigration<Map<String, Any>> {
    override suspend fun shouldMigrate(currentData: Map<String, Any>): Boolean = !marker.exists()

    override suspend fun migrate(currentData: Map<String, Any>): Map<String, Any> {
        if (reset) return currentData
        val result = currentData.toMutableMap()
        val old = defaults()
        // The encrypted settings screen is authoritative. XML can only supply missing values.
        val toggles = listOf(
            BooleanKey.OApsAIMIContextEnabled, BooleanKey.OApsAIMIContextLLMEnabled,
            BooleanKey.AimiHealthConnectWriteBgEnable, BooleanKey.AimiPhysioAssistantEnable,
            BooleanKey.AimiPhysioLLMAnalysisEnable, BooleanKey.AimiPhysioSleepDataEnable, BooleanKey.AimiPhysioHRVDataEnable
        )
        for (setting in toggles) {
            val stored = old[setting.key] as? Boolean ?: continue
            // The context screen used XML while the loop read DataStore. Never turn a disabled
            // context or LLM switch back on when these two sources disagree.
            if (setting == BooleanKey.OApsAIMIContextEnabled || setting == BooleanKey.OApsAIMIContextLLMEnabled) {
                result[setting.key] = stored && currentData[setting.key] != false
            } else {
                result.putIfAbsent(setting.key, stored)
            }
        }
        StringKey.entries.filter { it.name.startsWith("AimiAdvisor") || it.name.startsWith("AimiGeminiOAuth") }.forEach { setting ->
            (old[setting.key] as? String)?.let { result.putIfAbsent(setting.key, it) }
        }

        // These had only XML writers. A value copied by the earlier general move can now be stale.
        listOf(BooleanNonKey.AimiGeminiEnabled, BooleanNonKey.AimiHealthSteps, BooleanNonKey.AimiPhoneSteps).forEach { key ->
            (old[key.key] as? Boolean)?.let { result[key.key] = it }
        }
        listOf(LongNonKey.AimiPhysioUpdated, LongNonKey.AimiHealthStepsSynced).forEach { key ->
            (old[key.key] as? Long)?.let { result[key.key] = it }
        }
        listOf(IntNonKey.AimiLunchMinutes, IntNonKey.AimiDinnerMinutes, IntNonKey.AimiBreakfastMinutes, IntNonKey.AimiHighCarbMinutes).forEach { key ->
            (old[key.key] as? Int)?.let { result[key.key] = it }
        }
        (old[StringKey.OApsAIMIContextStorage.key] as? String)?.let { result[StringKey.OApsAIMIContextStorage.key] = it }
        (old[StringNonKey.AimiActivitySource.key] as? String)?.let { result[StringNonKey.AimiActivitySource.key] = it }

        // Absence is significant for OAuth. A logout removed these from XML only.
        for (key in listOf(StringNonKey.AimiGeminiAccess, StringNonKey.AimiGeminiRefresh, StringNonKey.AimiGeminiVerifier, StringNonKey.AimiGeminiState)) {
            val value = old[key.key] as? String
            if (value == null) result.remove(key.key) else result[key.key] = value
        }
        val expiry = old[LongNonKey.AimiGeminiExpiry.key] as? Long
        if (expiry == null) result.remove(LongNonKey.AimiGeminiExpiry.key) else result[LongNonKey.AimiGeminiExpiry.key] = expiry

        (named("AimiAdvisorHistory")["history_log"] as? String)?.let { result[StringNonKey.AimiAdvisorHistory.key] = it }
        val cache = named("aimi_gemini_cache")
        (cache["available_models_json"] as? String)?.let { result[StringNonKey.AimiGeminiModels.key] = it }
        (cache["cache_ts"] as? Long)?.let { result[LongNonKey.AimiGeminiCachedAt.key] = it }
        val permissions = named("aimi_permission_tracking")["requested_runtime_permissions"] as? Set<*>
        if (permissions != null) result[StringNonKey.AimiRequestedPermissions.key] = permissions.filterIsInstance<String>().sorted().joinToString("\n")

        val pin = named("nsclient_secure_prefs")
        (pin["remote_control_pin"] as? String)?.let { result[StringNonKey.NsClientRemotePin.key] = it }
        (pin["pin_enabled"] as? Boolean)?.let { result[BooleanNonKey.NsClientPinEnabled.key] = it }
        val sos = named("aimi_sos_advanced_prefs")
        if (sos.isNotEmpty()) {
            result[StringNonKey.AimiSosState.key] = AimiSosState(
                sos["first_below_threshold_time"] as? Long ?: 0L,
                sos["last_action_time"] as? Long ?: 0L,
                sos["last_action_was_sms"] as? Boolean ?: false
            ).encode()
        }
        return result
    }

    override suspend fun cleanUp() {
        marker.createNewFile()
    }
}
