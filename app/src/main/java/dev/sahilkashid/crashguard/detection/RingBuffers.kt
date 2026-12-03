package dev.sahilkashid.crashguard.detection

/** Fixed-size ring of timestamped 3-axis samples. Oldest are overwritten. */
class Vec3Ring(val capacity: Int) {
    private val t = LongArray(capacity)
    private val x = FloatArray(capacity)
    private val y = FloatArray(capacity)
    private val z = FloatArray(capacity)
    private var head = 0
    var size = 0
        private set

    fun add(tNs: Long, vx: Float, vy: Float, vz: Float) {
        t[head] = tNs; x[head] = vx; y[head] = vy; z[head] = vz
        head = (head + 1) % capacity
        if (size < capacity) size++
    }

    fun clear() { head = 0; size = 0 }

    /** i = 0 is the oldest retained sample. */
    private fun idx(i: Int) = (head - size + i + capacity) % capacity
    fun time(i: Int) = t[idx(i)]
    fun x(i: Int) = x[idx(i)]
    fun y(i: Int) = y[idx(i)]
    fun z(i: Int) = z[idx(i)]
    val newestTime: Long? get() = if (size == 0) null else time(size - 1)

    /** Visits samples with fromNs <= t <= toNs, oldest first. */
    inline fun forRange(fromNs: Long, toNs: Long, f: (Int) -> Unit) {
        for (i in 0 until size) {
            val ti = time(i)
            if (ti < fromNs) continue
            if (ti > toNs) break
            f(i)
        }
    }
}

class ScalarRing(val capacity: Int) {
    private val t = LongArray(capacity)
    private val v = DoubleArray(capacity)
    private var head = 0
    var size = 0
        private set

    fun add(tNs: Long, value: Double) {
        t[head] = tNs; v[head] = value
        head = (head + 1) % capacity
        if (size < capacity) size++
    }

    fun clear() { head = 0; size = 0 }
    private fun idx(i: Int) = (head - size + i + capacity) % capacity
    fun time(i: Int) = t[idx(i)]
    fun value(i: Int) = v[idx(i)]

    fun valuesIn(fromNs: Long, toNs: Long): List<Double> {
        val out = ArrayList<Double>()
        for (i in 0 until size) if (time(i) in fromNs..toNs) out.add(value(i))
        return out
    }
}
