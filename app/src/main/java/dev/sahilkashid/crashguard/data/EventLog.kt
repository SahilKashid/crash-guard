package dev.sahilkashid.crashguard.data

import dev.sahilkashid.crashguard.BuildConfig
import dev.sahilkashid.crashguard.detection.CandidateResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** One logged candidate, as stored and shown on the Events screen. */
data class EventRecord(
    val atMs: Long,
    val fired: Boolean,
    val verdict: String,
    val probability: Double,
    val z: Double,
    val sensitivity: String,
    val features: Map<String, Any?>,
    val contributions: Map<String, Double>,
) {
    /** Strongest terms either way, for a one-line "why". */
    fun topReasons(n: Int = 3): List<Pair<String, Double>> =
        contributions.entries.filter { it.value != 0.0 }.sortedByDescending { kotlin.math.abs(it.value) }.take(n).map { it.key to it.value }

    companion object {
        fun from(result: CandidateResult, atMs: Long) = EventRecord(
            atMs = atMs,
            fired = result.fired,
            verdict = result.verdict,
            probability = result.score.probability,
            z = result.score.z,
            sensitivity = result.sensitivity.name,
            features = result.features.toMap(),
            contributions = result.score.contributions,
        )
    }
}

object EventCodec {
    /** org.json may hand back BigDecimal/Integer/Long depending on platform; keep Double/Int. */
    private fun plain(v: Any?): Any? = when (v) {
        is Int, is Long -> (v as Number).toInt()
        is java.math.BigDecimal -> if (v.scale() <= 0 && v.abs() < java.math.BigDecimal(Int.MAX_VALUE)) v.toInt() else v.toDouble()
        is Number -> v.toDouble()
        else -> v
    }

    fun toJson(r: EventRecord): JSONObject = JSONObject().apply {
        put("atMs", r.atMs)
        put("fired", r.fired)
        put("verdict", r.verdict)
        put("probability", r.probability)
        put("z", r.z)
        put("sensitivity", r.sensitivity)
        put("features", JSONObject().apply { r.features.forEach { (k, v) -> put(k, v ?: JSONObject.NULL) } })
        put("contributions", JSONObject().apply { r.contributions.forEach { (k, v) -> put(k, v) } })
    }

    fun fromJson(line: String): EventRecord? = try {
        val o = JSONObject(line)
        val f = o.getJSONObject("features")
        val c = o.getJSONObject("contributions")
        EventRecord(
            atMs = o.getLong("atMs"),
            fired = o.getBoolean("fired"),
            verdict = o.getString("verdict"),
            probability = o.getDouble("probability"),
            z = o.getDouble("z"),
            sensitivity = o.optString("sensitivity", "NORMAL"),
            features = linkedMapOf<String, Any?>().apply {
                f.keys().forEach { k -> put(k, if (f.isNull(k)) null else plain(f.get(k))) }
            },
            contributions = linkedMapOf<String, Double>().apply { c.keys().forEach { k -> put(k, c.getDouble(k)) } },
        )
    } catch (_: Exception) {
        null
    }
}

/** Newest-last JSON-lines file, capped at [cap] records. Local only. */
class EventLog(private val file: File, private val cap: Int = 300) {
    private companion object { const val TRIM_SLACK = 50 }

    private val lock = Any()
    private val _version = MutableStateFlow(0)
    val version: StateFlow<Int> = _version

    private var count = -1

    /**
     * Appends one line. It used to read the whole file and rewrite it (up to 300 records, ~350 KB)
     * for every candidate; now it only rewrites when the cap is passed, about once per 50 candidates.
     */
    fun append(record: EventRecord) = synchronized(lock) {
        file.parentFile?.mkdirs()
        if (count < 0) count = if (file.exists()) file.readLines().count { it.isNotBlank() } else 0
        val line = EventCodec.toJson(record).toString()
        if (count > 0 && file.exists() && !file.readTailNewline()) file.appendText("\n")
        file.appendText(line + "\n")
        count++
        if (count > cap + TRIM_SLACK) {
            val kept = file.readLines().filter { it.isNotBlank() }.takeLast(cap)
            val tmp = File(file.path + ".tmp")
            tmp.writeText(kept.joinToString("\n", postfix = "\n"))
            tmp.renameTo(file)
            count = kept.size
        }
        _version.value++
    }

    private fun File.readTailNewline(): Boolean = try {
        java.io.RandomAccessFile(this, "r").use { r ->
            if (r.length() == 0L) true else { r.seek(r.length() - 1); r.read() == '\n'.code }
        }
    } catch (_: Exception) {
        true
    }

    /** Newest first. */
    fun read(): List<EventRecord> = synchronized(lock) {
        if (!file.exists()) emptyList() else file.readLines().filter { it.isNotBlank() }.takeLast(cap)
            .mapNotNull { EventCodec.fromJson(it) }.reversed()
    }

    fun clear() = synchronized(lock) {
        file.delete()
        count = 0
        _version.value++
    }

    fun exportJson(): String = JSONObject()
        .put("app", "Crash Guard")
        .put("version", BuildConfig.VERSION_NAME)
        .put("events", JSONArray().apply { read().forEach { put(EventCodec.toJson(it)) } })
        .toString(2)
}
