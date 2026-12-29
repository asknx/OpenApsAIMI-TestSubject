package app.aaps.plugins.aps.openAPSAIMI.keys

import app.aaps.core.keys.ExportableKeys
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AimiNightAlarmKeysTest {

    @Test
    fun allNightAlarmKeys_areBackupExportable() {
        assertTrue(AimiNightAlarmKeys.allKeys.isNotEmpty())
        AimiNightAlarmKeys.allKeys.forEach { key ->
            assertTrue(key.exportable, "Key ${key.key} must have exportable = true")
            assertTrue(
                ExportableKeys.isCustomExportableKeyPrefix(key.key),
                "Key ${key.key} must match ExportableKeys prefix"
            )
        }
    }
}
