package ocria

/** Wall-clock accumulator for pipeline stages, in milliseconds. */
class Timings {
    private val order = ArrayList<String>()
    private val sums = LinkedHashMap<String, Double>()
    private val open = ArrayDeque<String>()

    @Synchronized
    fun add(stage: String, ms: Double) {
        if (!sums.containsKey(stage)) order.add(stage)
        sums[stage] = (sums[stage] ?: 0.0) + ms
    }

    fun begin(stage: String) {
        open.addLast(stage)
        marks[stage] = System.nanoTime()
    }

    fun end(stage: String = open.removeLast()) {
        val t0 = marks.remove(stage) ?: return
        add(stage, (System.nanoTime() - t0) / 1_000_000.0)
    }

    inline fun <T> stage(name: String, body: () -> T): T {
        begin(name)
        try {
            return body()
        } finally {
            end(name)
        }
    }

    /** Adds `self` into `other`, useful when a worker returns its own timings. */
    fun mergeInto(other: Timings) {
        for ((k, v) in sums) other.add(k, v)
    }

    fun snapshot(): Map<String, Double> {
        val out = LinkedHashMap<String, Double>()
        for (k in order) sums[k]?.let { out[k] = Math.round(it * 10.0) / 10.0 }
        return out
    }

    private companion object {
        val marks = HashMap<String, Long>()
    }
}
