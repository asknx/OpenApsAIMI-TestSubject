package app.aaps.settingsstore

import app.aaps.core.keys.AimiSosState
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.BooleanNonKey
import app.aaps.core.keys.ExportableKeys
import app.aaps.core.keys.StringKey
import app.aaps.core.keys.IntNonKey
import app.aaps.core.keys.LongNonKey
import app.aaps.core.keys.StringNonKey
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class AimiStateMigrationTest {
    @Test
    fun preservesStateAndHonoursClearedCredentials(@TempDir dir: File) = runTest {
        val old = mapOf(
            "aimi_mode_lunch_duration" to 75,
            "aimi_health_connect_last_sync_ms" to 4567L,
            "gemini_oauth_access_token" to "fixture",
            "aimi_activity_source_mode" to "hc_only",
            BooleanKey.AimiHealthConnectWriteBgEnable.key to true
        )
        val named = mapOf(
            "aimi_sos_advanced_prefs" to mapOf("first_below_threshold_time" to 12L, "last_action_time" to 34L, "last_action_was_sms" to true),
            "nsclient_secure_prefs" to mapOf("remote_control_pin" to "0012", "pin_enabled" to false),
            "aimi_permission_tracking" to mapOf("requested_runtime_permissions" to setOf("b", "a")),
            "AimiAdvisorHistory" to mapOf("history_log" to "[]"),
            "aimi_gemini_cache" to mapOf("available_models_json" to "model", "cache_ts" to 345L)
        )
        val migration = AimiStateMigration(File(dir, "marker"), { old }) { named[it].orEmpty() }
        val current = mapOf(BooleanKey.AimiHealthConnectWriteBgEnable.key to false, "gemini_oauth_refresh_token" to "obsolete")
        assertThat(migration.shouldMigrate(current)).isTrue()
        val data = migration.migrate(current)
        assertThat(data[BooleanKey.AimiHealthConnectWriteBgEnable.key]).isEqualTo(false)
        assertThat(data[IntNonKey.AimiLunchMinutes.key]).isEqualTo(75)
        assertThat(data[LongNonKey.AimiHealthStepsSynced.key]).isEqualTo(4567L)
        assertThat(data[StringNonKey.AimiActivitySource.key]).isEqualTo("hc_only")
        assertThat(data[StringNonKey.AimiGeminiAccess.key]).isEqualTo("fixture")
        assertThat(data).doesNotContainKey(StringNonKey.AimiGeminiRefresh.key)
        assertThat(data[StringNonKey.NsClientRemotePin.key]).isEqualTo("0012")
        assertThat(data[BooleanNonKey.NsClientPinEnabled.key]).isEqualTo(false)
        assertThat(data[StringNonKey.AimiRequestedPermissions.key]).isEqualTo("a\nb")
        assertThat(data[StringNonKey.AimiAdvisorHistory.key]).isEqualTo("[]")
        assertThat(data[StringNonKey.AimiGeminiModels.key]).isEqualTo("model")
        assertThat(data[LongNonKey.AimiGeminiCachedAt.key]).isEqualTo(345L)
        assertThat(AimiSosState.decode(data[StringNonKey.AimiSosState.key] as String)).isEqualTo(AimiSosState(12, 34, true))
        assertThat(migration.migrate(data)).isEqualTo(data)
        migration.cleanUp()
        assertThat(migration.shouldMigrate(data - StringNonKey.NsClientRemotePin.key)).isFalse()
    }

    @Test
    fun resetDoesNotRestoreCredentials(@TempDir dir: File) = runTest {
        val migration = AimiStateMigration(File(dir, "marker"), { error("unexpected XML read") }, reset = true) {
            error("unexpected private data read")
        }
        assertThat(migration.migrate(emptyMap())).isEmpty()
        migration.cleanUp()
        assertThat(migration.shouldMigrate(emptyMap())).isFalse()
    }

    @Test
    fun disagreementCannotEnableContext(@TempDir dir: File) = runTest {
        val local = BooleanKey.OApsAIMIContextEnabled.key
        val llm = BooleanKey.OApsAIMIContextLLMEnabled.key
        val migration = AimiStateMigration(File(dir, "marker"), { mapOf(local to false, llm to true) }) { emptyMap<String, Any>() }
        val data = migration.migrate(mapOf(local to true, llm to false))
        assertThat(data[local]).isEqualTo(false)
        assertThat(data[llm]).isEqualTo(false)
    }

    @Test
    fun privateStateStaysLocal() {
        assertThat(ExportableKeys.isCustomExportableKeyPrefix(BooleanKey.AimiHealthConnectWriteBgEnable.key)).isTrue()
        listOf<app.aaps.core.keys.interfaces.NonPreferenceKey>(
            StringKey.AimiGeminiOAuthClientSecret, StringNonKey.AimiGeminiModels, LongNonKey.AimiGeminiCachedAt,
            BooleanNonKey.NsClientPinEnabled, StringNonKey.AimiGeminiRefresh, StringNonKey.AimiGeminiAccess, StringNonKey.AimiGeminiVerifier,
            StringNonKey.NsClientRemotePin, StringNonKey.AimiSosState, StringNonKey.AimiAdvisorHistory).forEach {
            assertThat(it.exportable).isFalse()
            assertThat(ExportableKeys.isCustomExportableKeyPrefix(it.key)).isFalse()
            assertThat(it.sync).isNull()
        }
    }
}
