package com.protree4ever.toolneuron.security

import java.util.concurrent.ConcurrentHashMap

class ToolRateLimiter(
    private val maxCallsPerMinute: Int = 30,
    private val maxCallsPerToolPerMinute: Int = 10
) {
    private val globalTimestamps = mutableListOf<Long>()
    private val perToolTimestamps = ConcurrentHashMap<String, MutableList<Long>>()
    private val lock = Any()

    fun tryAcquire(toolName: String): Boolean = synchronized(lock) {
        val now = System.currentTimeMillis()
        val windowStart = now - 60_000L

        globalTimestamps.removeAll { it < windowStart }
        if (globalTimestamps.size >= maxCallsPerMinute) return false

        val toolList = perToolTimestamps.getOrPut(toolName) { mutableListOf() }
        toolList.removeAll { it < windowStart }
        if (toolList.size >= maxCallsPerToolPerMinute) return false

        globalTimestamps.add(now)
        toolList.add(now)
        true
    }
}
