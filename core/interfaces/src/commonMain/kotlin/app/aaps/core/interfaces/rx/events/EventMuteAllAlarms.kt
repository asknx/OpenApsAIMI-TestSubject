package app.aaps.core.interfaces.rx.events

/**
 * Sent when the user explicitly presses a "Mute all" control inside the app UI.
 * Listeners (such as `NightAlarmEngine`) may silence/acknowledge an actively ringing alarm.
 * Never emitted on a passive notification swipe.
 */
data class EventMuteAllAlarms(val reason: String = "Manual UI mute") : Event()
