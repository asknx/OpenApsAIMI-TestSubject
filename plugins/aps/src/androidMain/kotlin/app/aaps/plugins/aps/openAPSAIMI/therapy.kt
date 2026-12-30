package app.aaps.plugins.aps.openAPSAIMI

import android.annotation.SuppressLint
import app.aaps.core.data.model.TE
import app.aaps.core.interfaces.db.PersistenceLayer
import kotlinx.coroutines.runBlocking
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

class Therapy(private val persistenceLayer: PersistenceLayer) {

    var sleepTime = false
    var sportTime = false
    var snackTime = false
    var lowCarbTime = false
    var highCarbTime = false
    var mealTime = false
    var bfastTime = false
    var lunchTime = false
    var dinnerTime = false
    var fastingTime = false
    var stopTime = false
    var calibrationTime = false
    var deleteEventDate: String? = null
    var deleteTime = false

    private var cachedEvents: List<TE> = emptyList()

    internal fun setCachedEventsForTest(events: List<TE>) {
        cachedEvents = events
    }

    @SuppressLint("CheckResult")
    fun updateStatesBasedOnTherapyEvents() {
        val now = System.currentTimeMillis()
        val fromTime = now - TimeUnit.DAYS.toMillis(1) // 24 hours lookback for most events

        cachedEvents = try {
            runBlocking { persistenceLayer.getTherapyEventDataFromTime(fromTime, true) }
        } catch (ignored: Exception) {
            emptyList()
        }

        resetAllStates()
        calibrationTime = false
        stopTime = false
        deleteEventDate = null

        cachedEvents.forEach { event ->
            val isActive = event.timestamp <= now && now - event.timestamp < event.duration

            when (event.type) {
                TE.Type.NOTE -> {
                    val note = event.note ?: return@forEach
                    if (!isModeNote(note)) return@forEach
                    val noteLower = note.lowercase()

                    if (normalizeNoteToken(note) == "stop" && isActive) stopTime = true
                    if (noteLower.contains("sleep") && isActive) sleepTime = true

                    val containsSport = noteLower.contains("sport")
                    val isWalking = noteLower.contains("marche") || noteLower.contains("walk")
                    if (containsSport && !isWalking && isActive) sportTime = true

                    if (matchesKeyword(note, "snack") && isActive) snackTime = true
                    if (matchesKeyword(note, "lowcarb") && isActive) lowCarbTime = true
                    if (matchesKeyword(note, "highcarb") && isActive) highCarbTime = true
                    if (matchesKeyword(note, "meal") && isActive) mealTime = true
                    if (matchesKeyword(note, "bfast") && isActive) bfastTime = true
                    if (matchesKeyword(note, "lunch") && isActive) lunchTime = true
                    if (matchesKeyword(note, "dinner") && isActive) dinnerTime = true
                    if (matchesKeyword(note, "fasting") && isActive) fastingTime = true

                    if (noteLower.contains("delete")) {
                        if (isActive) deleteTime = true
                        val extractedDate = extractDateFromDeleteEvent(note)
                        if (extractedDate != null) deleteEventDate = extractedDate
                    }
                }
                TE.Type.FINGER_STICK_BG_VALUE -> {
                    if (now - event.timestamp <= TimeUnit.MINUTES.toMillis(15) && isActive) {
                        calibrationTime = true
                    }
                }
                else -> Unit
            }
        }

        if (stopTime) {
            resetAllStates()
            val stopped = cachedEvents.filter { canStop(it, now) }
            runBlocking {
                stopped.forEach {
                    persistenceLayer.invalidateTherapyEvent(
                        it.id, app.aaps.core.data.ue.Action.TREATMENT,
                        app.aaps.core.data.ue.Sources.Aaps, it.note, emptyList()
                    )
                }
            }
            cachedEvents = cachedEvents - stopped.toSet()
        }
    }

    private fun resetAllStates() {
        sleepTime = false
        sportTime = false
        snackTime = false
        lowCarbTime = false
        highCarbTime = false
        mealTime = false
        bfastTime = false
        lunchTime = false
        dinnerTime = false
        fastingTime = false
        deleteTime = false
    }

    private fun extractDateFromDeleteEvent(note: String?): String? {
        val deletePattern = Pattern.compile("delete (\\d{2}/\\d{2}/\\d{4})", Pattern.CASE_INSENSITIVE)
        val matcher = deletePattern.matcher(note ?: "")
        return if (matcher.find()) matcher.group(1) else null
    }

    /**
     * Returns the time elapsed since the last event matching the keyword in minutes.
     * Supports space-insensitive matching and aliases ("highcarb" ↔ "high carb",
     * "bfast" ↔ "breakfast", "lowcarb" ↔ "low carb").
     * Reuses cached events (24h window) without artificial 60-minute truncation.
     */
    fun getTimeElapsedSinceLastEvent(keyword: String, nowMs: Long = System.currentTimeMillis()): Long {
        val lastEvent = cachedEvents.asSequence()
            .filter { it.type == TE.Type.NOTE && it.isValid && isModeNote(it.note) }
            .filter { it.timestamp <= nowMs }
            .filter { matchesKeyword(it.note, keyword) }
            .maxByOrNull { it.timestamp }

        lastEvent?.let {
            val elapsedMinutes = (nowMs - it.timestamp) / 60_000L
            if (elapsedMinutes >= 0) return elapsedMinutes
        }
        return -1L
    }

    companion object {
        internal fun isModeNote(note: String?): Boolean =
            !note.isNullOrBlank() && !note.trimStart().startsWith("AIMI_CONTEXT:", ignoreCase = true)

        internal fun canStop(event: TE, now: Long): Boolean =
            event.type == TE.Type.NOTE && event.isValid && event.timestamp <= now &&
                now - event.timestamp < event.duration && normalizeNoteToken(event.note.orEmpty()) in
                setOf("sleep", "sport", "snack", "lowcarb", "highcarb", "meal", "bfast", "breakfast", "lunch", "dinner", "fasting", "delete")

        private val WHITESPACE_AND_SEPARATORS = Regex("[\\s_-]+")

        private val KEYWORD_ALIASES: Map<String, List<String>> = mapOf(
            "highcarb" to listOf("highcarb"),
            "lowcarb" to listOf("lowcarb"),
            "bfast" to listOf("bfast", "breakfast"),
            "breakfast" to listOf("breakfast", "bfast")
        )

        internal fun normalizeNoteToken(input: String): String =
            input.lowercase().replace(WHITESPACE_AND_SEPARATORS, "")

        internal fun matchesKeyword(note: String?, keyword: String): Boolean {
            if (note.isNullOrBlank() || keyword.isBlank()) return false
            val normalizedNote = normalizeNoteToken(note)
            val normalizedKeyword = normalizeNoteToken(keyword)
            val aliases = KEYWORD_ALIASES[normalizedKeyword] ?: listOf(normalizedKeyword)
            return aliases.any { normalizedNote.contains(it) }
        }
    }
}
