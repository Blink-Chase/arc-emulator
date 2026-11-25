package com.blinkchase.arc

/** One lookup per game; automatic misses cool down, explicit refresh can retry. */
internal class ArtworkRequestGate(private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val retryMs: Long = 10 * 60 * 1000L, private val capacity: Int = 256) {
    private val active = mutableSetOf<String>()
    private val misses = LinkedHashMap<String, Long>()
    @Synchronized fun acquire(key: String, force: Boolean): Boolean {
        val time = now()
        misses.entries.removeAll { time - it.value >= retryMs }
        if (key in active || (!force && key in misses)) return false
        active.add(key); return true
    }
    @Synchronized fun finish(key: String, success: Boolean?) {
        active.remove(key)
        if (success == false) {
            misses.remove(key); misses[key] = now()
            while (misses.size > capacity) misses.remove(misses.keys.first())
        } else if (success == true) misses.remove(key)
    }
}
