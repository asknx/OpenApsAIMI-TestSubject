package app.aaps.core.keys

object ExportableKeys {
    // A legacy prefix must never override an explicitly local key.
    private val deviceOnly by lazy {
        buildList<app.aaps.core.keys.interfaces.NonPreferenceKey> {
            addAll(StringKey.entries)
            addAll(StringNonKey.entries)
            addAll(LongNonKey.entries)
            addAll(BooleanNonKey.entries)
        }
            .filterNot { it.exportable }.mapTo(mutableSetOf()) { it.key }
    }

    fun isCustomExportableKeyPrefix(key: String): Boolean {
        if (key in deviceOnly) return false
        return key.startsWith("aimi_") ||
            key.startsWith("key_oaps_aimi_") ||
            key.startsWith("oa_aimi_") ||
            key.startsWith("key_aimi_") ||
            key.startsWith("apex_") ||
            key.startsWith("garmin_") ||
            key.startsWith("LocalProfile_") ||
            key.startsWith("Objectives_")
    }
}
