package app.aaps.core.keys

/** A single preference keeps the action time and action type together across restarts. */
data class AimiSosState(val firstBelow: Long = 0, val lastAction: Long = 0, val wasSms: Boolean = false) {
    fun encode(): String = "$firstBelow,$lastAction,$wasSms"

    companion object {
        fun decode(value: String): AimiSosState {
            val parts = value.split(',')
            return AimiSosState(
                parts.getOrNull(0)?.toLongOrNull() ?: 0L,
                parts.getOrNull(1)?.toLongOrNull() ?: 0L,
                parts.getOrNull(2).toBoolean()
            )
        }
    }
}
