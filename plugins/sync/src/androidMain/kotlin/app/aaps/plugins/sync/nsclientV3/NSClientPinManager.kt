package app.aaps.plugins.sync.nsclientV3

import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.BooleanNonKey
import app.aaps.core.keys.StringNonKey
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * Secure PIN storage and validation for NSClient Remote Control.
 */
@SingleIn(AppScope::class)
class NSClientPinManager @Inject constructor(
    private val preferences: Preferences
) {

    /**
     * Save PIN securely (encrypted).
     */
    fun savePin(pin: String) {
        preferences.put(StringNonKey.NsClientRemotePin, pin)
        preferences.put(BooleanNonKey.NsClientPinEnabled, true)
    }

    /**
     * Get stored PIN (decrypted). Returns empty string if not set.
     */
    fun getPin(): String {
        return preferences.get(StringNonKey.NsClientRemotePin)
    }

    /**
     * Validate provided PIN against stored one.
     */
    fun validatePin(inputPin: String): Boolean {
        if (!isPinEnabled()) return false
        val storedPin = getPin()
        if (storedPin.isEmpty()) return false
        return inputPin.trim() == storedPin.trim()
    }

    /**
     * Check if PIN is configured.
     */
    fun isPinEnabled(): Boolean {
        return preferences.get(BooleanNonKey.NsClientPinEnabled) && getPin().isNotEmpty()
    }

    /**
     * Clear PIN (for logout/reset scenarios).
     */
    fun clearPin() {
        preferences.put(BooleanNonKey.NsClientPinEnabled, false)
        preferences.remove(StringNonKey.NsClientRemotePin)
    }

    /**
     * Check if PIN needs to be configured (first-time setup).
     */
    fun needsConfiguration(): Boolean {
        return !isPinEnabled()
    }
}
