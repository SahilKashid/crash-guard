package dev.sahilkashid.crashguard.detection

/**
 * Every detection threshold lives here. Tune these, not the detector.
 * Times are milliseconds on the elapsed-realtime clock; speeds are km/h;
 * accelerations are g of linear (gravity-free) acceleration.
 */
object CrashThresholds {
    /** Linear-acceleration spike that counts as an impact on its own. */
    const val IMPACT_G = 4.0

    /** Lower impact bar when a loud sound spike lands close to it. */
    const val IMPACT_G_WITH_SOUND = 3.0

    /** User-adjustable range for [IMPACT_G]. */
    const val IMPACT_G_MIN = 2.5
    const val IMPACT_G_MAX = 8.0

    /** Peak mic level (dBFS) that counts as a loud bang. 0 dBFS is full scale. */
    const val LOUD_SOUND_DBFS = -3.0

    /** A sound spike pairs with an impact if they are this close in time. */
    const val SOUND_PAIRING_WINDOW_MS = 1_500L

    /** The car must have been doing at least this speed shortly before the impact. */
    const val PRE_IMPACT_MIN_SPEED_KMH = 25.0

    /** How far back before the impact to look for that speed. */
    const val PRE_IMPACT_LOOKBACK_MS = 10_000L

    /** At or below this the car counts as stopped. */
    const val STOPPED_SPEED_KMH = 5.0

    /** The stop must show up within this long after the impact (GPS lags 1–3 s). */
    const val SPEED_DROP_WINDOW_MS = 8_000L

    /** After stopping, the phone must stay stationary this long before alerting. */
    const val STATIONARY_CONFIRM_MS = 6_000L

    /** Countdown before contacts are alerted. */
    const val COUNTDOWN_DEFAULT_S = 30
    const val COUNTDOWN_MIN_S = 10
    const val COUNTDOWN_MAX_S = 120

    /** Default number to call. 112 is India's emergency number. */
    const val DEFAULT_CALL_NUMBER = "112"

    const val STANDARD_GRAVITY = 9.80665

    fun clampImpactG(value: Double): Double = value.coerceIn(IMPACT_G_MIN, IMPACT_G_MAX)

    fun clampCountdown(seconds: Int): Int = seconds.coerceIn(COUNTDOWN_MIN_S, COUNTDOWN_MAX_S)
}
