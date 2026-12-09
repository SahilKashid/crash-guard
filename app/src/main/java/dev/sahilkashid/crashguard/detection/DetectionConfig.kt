package dev.sahilkashid.crashguard.detection

/**
 * Every detection threshold, window and classifier weight lives here.
 * Time is nanoseconds on the elapsed-realtime clock unless a name says otherwise.
 * Accelerations are in g, speeds in km/h, rotation in degrees, pressure in hPa.
 */
/**
 * How sure the detector must be. Beyond the score threshold, each level sets the smallest genuine
 * impact (peak g and jerk) and how many independent signals must back it up.
 */
enum class Sensitivity(
    val label: String,
    val fireProbability: Double,
    val impactFloorG: Double,
    val jerkFloorGps: Double,
    val minCorroboration: Int,
) {
    LOW("Low", 0.85, impactFloorG = 3.0, jerkFloorGps = 80.0, minCorroboration = 2),
    NORMAL("Normal", 0.70, impactFloorG = 2.5, jerkFloorGps = 60.0, minCorroboration = 1),
    HIGH("High", 0.50, impactFloorG = 2.5, jerkFloorGps = 50.0, minCorroboration = 1),
    ;

    companion object {
        fun parse(name: String?): Sensitivity = entries.firstOrNull { it.name == name } ?: NORMAL
    }
}

/** A linear ramp: 0 at or below [lo], 1 at or above [hi]. */
data class Ramp(val lo: Double, val hi: Double) {
    fun of(v: Double): Double = if (hi == lo) (if (v >= hi) 1.0 else 0.0) else ((v - lo) / (hi - lo)).coerceIn(0.0, 1.0)
}

/** One term of the score: weight × ramp(feature). Negative weights are guards. */
data class Term(val weight: Double, val ramp: Ramp)

data class Weights(
    val bias: Double = -6.0,
    val peak: Term = Term(2.0, Ramp(2.5, 8.0)),               // g
    val deltaV: Term = Term(3.0, Ramp(4.0, 20.0)),            // km/h, integrated over the pulse
    val jerk: Term = Term(0.3, Ramp(150.0, 1500.0)),          // g/s
    val duration: Term = Term(1.5, Ramp(30.0, 120.0)),        // ms of the pulse above 1 g
    val horizontal: Term = Term(0.8, Ramp(0.5, 0.9)),         // fraction of the pulse not along gravity
    val lateral: Term = Term(1.0, Ramp(0.5, 0.9)),            // |sin| vs. the learned forward axis (side impact)
    val rotation: Term = Term(2.0, Ramp(90.0, 270.0)),        // degrees turned within the window (rollover)
    val orientation: Term = Term(0.7, Ramp(30.0, 150.0)),     // degrees the phone ended up tilted
    val pressure: Term = Term(1.5, Ramp(0.3, 2.0)),           // hPa rise (airbag / cabin pressure)
    val loudness: Term = Term(0.8, Ramp(-12.0, -1.0)),        // dBFS peak
    val soundShape: Term = Term(0.7, Ramp(0.3, 0.8)),         // 0..1 crash-like spectrum + onset
    val speedAtImpact: Term = Term(1.5, Ramp(15.0, 50.0)),    // km/h just before the impact
    val speedDrop: Term = Term(2.5, Ramp(0.5, 0.95)),         // fraction of that speed lost afterwards
    val stillAfter: Term = Term(1.0, Ramp(2.0, 6.0)),         // seconds stopped / motionless afterwards
    val headingChange: Term = Term(0.5, Ramp(45.0, 120.0)),   // degrees of GPS bearing change (spin)
    val secondaryImpacts: Term = Term(0.5, Ramp(0.0, 2.0)),   // extra triggers during the event
    val movingAfter: Term = Term(-4.0, Ramp(10.0, 20.0)),     // km/h still being driven afterwards
    val freeFall: Term = Term(-5.0, Ramp(60.0, 250.0)),       // ms of free fall before the impact (dropped phone)
    /** Evidence of an ordinary turn (0..1), see [CrashFeatures.turn]. */
    val turn: Double = -4.0,
)

data class DetectionConfig(
    val sensitivity: Sensitivity = Sensitivity.NORMAL,
    val weights: Weights = Weights(),

    // Triggers that open a candidate.
    val triggerG: Double = 2.5,
    val rotationTriggerDeg: Double = 150.0,          // turned within ~1 s
    val rotationDecayS: Double = 1.0,

    // Impact pulse.
    val pulseFloorG: Double = 1.0,
    val pulseGapMs: Double = 15.0,
    val pulseMaxHalfMs: Double = 300.0,
    val peakSearchMs: Long = 1_000,                  // strongest sample within this long after the trigger
    val freeFallG: Double = 0.35,
    val freeFallLookbackMs: Long = 1_000,

    // Windows around the trigger, ms.
    val gravityBeforeFromMs: Long = -1_500,
    val gravityBeforeToMs: Long = -300,
    val gravityAfterFromMs: Long = 2_000,
    val gravityAfterToMs: Long = 3_000,
    val rotationFromMs: Long = -500,
    val rotationToMs: Long = 3_000,
    // Turning: yaw over the same span as the GPS bearing comparison.
    val yawFromMs: Long = -3_000,
    val yawToMs: Long = 4_000,
    /** Yaw at least this, with a matching GPS bearing change and no big hit, is a turn. */
    val turnMinYawDeg: Double = 60.0,
    /** A hit this hard is never written off as a turn (a spin after a side impact). */
    val turnMaxPeakG: Double = 4.0,
    // Rollover without an impact pulse: this much roll/pitch, and a tilt that persists.
    val rolloverRotationDeg: Double = 150.0,
    val rolloverTiltDeg: Double = 60.0,
    /**
     * A rollover happens at speed: the last fix before the trigger must still show vehicle speed
     * ([vehicleKmh]). A car that had already slowed to a crawl is pulling in or parking, and the roll is the
     * phone coming out of its mount. Without any fix, the fastest recent fix stands in.
     */
    val rolloverNeedsSpeedAtTrigger: Boolean = true,
    /** A rollover hits the ground: at least this peak (the level that opens an impact candidate). A 1.6 g phone flip is not one. */
    val rolloverMinPeakG: Double = 2.5,
    /** Coming to a stop only counts as a crash-sized speed drop from at least this speed at the trigger. */
    val speedDropMinKmh: Double = 12.0,
    val pressureBaselineFromMs: Long = -5_000,
    val pressureBaselineToMs: Long = -500,
    val pressureSpikeToMs: Long = 3_000,
    val soundFromMs: Long = -500,
    val soundToMs: Long = 1_500,
    val soundBackgroundFromMs: Long = -3_500,
    val featuresReadyMs: Long = 3_200,

    // Context gate. Armed only after real vehicle travel: two accurate fixes at [vehicleKmh] or more,
    // at most [vehicleSustainGapMs] apart, within the last [gateVehicleLookbackMs] (or, while
    // Activity Recognition currently says in a vehicle, [gateArVehicleLookbackMs]). Running pace is not a vehicle.
    val vehicleKmh: Double = 25.0,
    val vehicleSustainGapMs: Long = 15_000,
    val vehicleMaxAccuracyM: Float = 25f,
    val gateVehicleLookbackMs: Long = 90_000,
    val gateArVehicleLookbackMs: Long = 180_000,
    /** Vehicle speed at impact: the fastest accurate fix in this span before the trigger. */
    val vehicleSpeedLookbackMs: Long = 10_000,
    // On foot: a hard veto unless the vehicle was clearly moving at impact ([onFootOverrideKmh]).
    val gaitFromMs: Long = -6_000,
    val gaitToMs: Long = -300,
    val stepsBeforeMs: Long = 20_000,
    val stepsBeforeMin: Int = 4,
    val stepsAfterMin: Int = 6,
    val arFootRecentMs: Long = 120_000,
    val onFootOverrideKmh: Double = 30.0,
    // A phone handled, dropped or tumbling (hand, pocket, seat): this much roll/pitch with no vehicle speed
    // (under [vehicleKmh] at the last fix before the trigger, or in the 10 s before). A car doesn't roll over at crawling pace, and a phone in a
    // mount doesn't turn half over, so it is the phone, whatever tilt it ends at.
    val tumbleRotationDeg: Double = 180.0,
    val inVehicleFreshMs: Long = 10 * 60_000,
    // Fixes come every 1-5 s with the battery-saving location plan, so look back far enough to find one.
    val speedAtImpactMaxAgeMs: Long = 6_000,

    // After the impact.
    val stoppedKmh: Double = 5.0,
    val movingAfterMinDelayMs: Long = 2_000,
    val stillConfirmMs: Long = 5_000,
    val stillAccelStdG: Double = 0.06,
    val decisionDeadlineMs: Long = 15_000,
    val gpsFreshMs: Long = 4_000,

    // Heading axis learning.
    val headingGravityTauS: Double = 20.0,
    val headingLearnMaxGapMs: Long = 6_000,           // consecutive fixes at most this far apart
    /** Sensor data may arrive in batches; when the accelerometer is this far behind, use wall time instead. */
    val accelStaleMs: Long = 5_000,

    // Logging.
    val logGateRejectsAboveG: Double = 3.5,
)

/** Alert defaults that are not part of detection. */
object AlertDefaults {
    const val COUNTDOWN_DEFAULT_S = 30
    const val COUNTDOWN_MIN_S = 10
    const val COUNTDOWN_MAX_S = 120
    const val CALL_NUMBER = "112" // India's emergency number
    const val STANDARD_GRAVITY = 9.80665

    fun clampCountdown(seconds: Int): Int = seconds.coerceIn(COUNTDOWN_MIN_S, COUNTDOWN_MAX_S)
}
