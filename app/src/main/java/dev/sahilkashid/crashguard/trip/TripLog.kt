package dev.sahilkashid.crashguard.trip

import android.content.Context
import dev.sahilkashid.crashguard.BuildConfig
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** One line of the trip detector log. */
data class TripLogEntry(val atMs: Long, val kind: String, val text: String)

/**
 * The trip detector log on disk: one tab-separated line per entry, oldest first.
 * Trimmed to [keepLines] when it passes [maxLines], so it never grows without bound.
 */
class TripLogStore(private val file: File, private val maxLines: Int = 1_500, private val keepLines: Int = 1_000) {
    private var lines = -1

    @Synchronized
    fun append(e: TripLogEntry) {
        if (lines < 0) lines = readLines().size
        file.parentFile?.mkdirs()
        file.appendText(encode(e) + "\n")
        lines++
        if (lines > maxLines) {
            val kept = readLines().takeLast(keepLines)
            file.writeText(kept.joinToString("\n", postfix = "\n"))
            lines = kept.size
        }
    }

    @Synchronized
    fun read(): List<TripLogEntry> = readLines().mapNotNull(::decode)

    @Synchronized
    fun clear() {
        file.delete()
        lines = 0
    }

    private fun readLines(): List<String> = if (file.exists()) file.readLines().filter { it.isNotBlank() } else emptyList()

    companion object {
        private fun clean(s: String) = s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')

        fun encode(e: TripLogEntry) = "${e.atMs}\t${clean(e.kind)}\t${clean(e.text)}"

        fun decode(line: String): TripLogEntry? {
            val parts = line.split('\t', limit = 3)
            if (parts.size < 3) return null
            val at = parts[0].toLongOrNull() ?: return null
            return TripLogEntry(at, parts[1], parts[2])
        }

        fun exportText(entries: List<TripLogEntry>, zone: ZoneId = ZoneId.systemDefault()): String {
            val f = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss xxx", Locale.US).withZone(zone)
            return entries.joinToString("\n") { "${f.format(Instant.ofEpochMilli(it.atMs))}  ${it.kind.padEnd(5)} ${it.text}" }
        }
    }
}

/**
 * The persistent trip detector log, shown on the Events screen, plus the few facts the
 * Settings "Detector status" line needs (registration and the last signal).
 */
object TripLog {
    /** Kinds that are signals from outside, as opposed to the app's own decisions. */
    val SIGNAL_KINDS = setOf("AR", "ACT", "LOC", "BT", "CAR")

    private const val PREFS = "trip_diag"
    private var store: TripLogStore? = null
    private val _version = MutableStateFlow(0)
    /** Bumps on every write, so the UI knows to re-read. */
    val version: StateFlow<Int> = _version

    private fun store(context: Context): TripLogStore = synchronized(this) {
        store ?: TripLogStore(File(context.applicationContext.filesDir, "trip_log.txt")).also { store = it }
    }

    fun log(context: Context, kind: String, text: String, atMs: Long = System.currentTimeMillis()) {
        try {
            store(context).append(TripLogEntry(atMs, kind, text))
            if (kind in SIGNAL_KINDS) {
                prefs(context).edit { putLong("event_at", atMs).putString("event_text", "$kind $text") }
            }
        } catch (_: Exception) {
            // Diagnostics must never break detection.
        }
        _version.value++
    }

    /** Records the latest signal for the status line without adding a log line. */
    fun noteSignal(context: Context, text: String, atMs: Long = System.currentTimeMillis()) {
        try { prefs(context).edit { putLong("event_at", atMs).putString("event_text", text) } } catch (_: Exception) {}
    }

    fun error(context: Context, what: String, t: Throwable) =
        log(context, "ERR", "$what: ${t.javaClass.simpleName}${t.message?.let { " · $it" } ?: ""}")

    fun entries(context: Context): List<TripLogEntry> = try { store(context).read() } catch (_: Exception) { emptyList() }

    fun clear(context: Context) {
        try { store(context).clear() } catch (_: Exception) {}
        _version.value++
    }

    fun exportText(context: Context): String =
        "Crash Guard ${BuildConfig.VERSION_NAME} trip detector log\n\n" + TripLogStore.exportText(entries(context))

    fun registered(context: Context, ok: Boolean, error: String?) {
        prefs(context).edit {
            putLong("reg_at", System.currentTimeMillis()).putBoolean("reg_ok", ok).putString("reg_err", error)
        }
        _version.value++
    }

    fun unregistered(context: Context) {
        prefs(context).edit { remove("reg_at").remove("reg_ok").remove("reg_err") }
        _version.value++
    }

    data class Diag(val registeredAtMs: Long, val registerOk: Boolean?, val registerError: String?, val lastEventAtMs: Long, val lastEventText: String?)

    fun diag(context: Context): Diag {
        val p = prefs(context)
        return Diag(
            registeredAtMs = p.getLong("reg_at", -1),
            registerOk = if (p.contains("reg_ok")) p.getBoolean("reg_ok", false) else null,
            registerError = p.getString("reg_err", null),
            lastEventAtMs = p.getLong("event_at", -1),
            lastEventText = p.getString("event_text", null),
        )
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
