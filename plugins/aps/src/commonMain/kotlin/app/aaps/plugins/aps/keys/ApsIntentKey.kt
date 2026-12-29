package app.aaps.plugins.aps.keys

import app.aaps.core.keys.PreferenceType
import app.aaps.core.keys.interfaces.IntentPreferenceKey
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.plugins.aps.ApsStrings

enum class ApsIntentKey(
    override val key: String,
    override val title: TextRef,
    override val summary: TextRef? = null,
    override val preferenceType: PreferenceType = PreferenceType.URL,
    // urlRef rather than urlResId: a resource id is an Android Int and means nothing off Android.
    override val urlRef: TextRef? = null,
    override val exportable: Boolean = false
) : IntentPreferenceKey {

    LinkToDocs(
        key = "aps_link_to_docs",
        title = ApsStrings.openapsama_link_to_preference_json_doc_txt,
        preferenceType = PreferenceType.URL,
        urlRef = ApsStrings.openapsama_link_to_preference_json_doc
    ),
    AimiNightAlarmSettings(
        key = "aimi_night_alarm_settings",
        title = ApsStrings.night_alarm_title,
        summary = ApsStrings.night_alarm_summary,
        preferenceType = PreferenceType.CLICK,
        exportable = false
    ),
    AimiSystemPermissions(
        key = "aimi_system_permissions",
        title = ApsStrings.sys_perm_title,
        summary = ApsStrings.sys_perm_summary,
        preferenceType = PreferenceType.CLICK,
        exportable = false
    )
}
