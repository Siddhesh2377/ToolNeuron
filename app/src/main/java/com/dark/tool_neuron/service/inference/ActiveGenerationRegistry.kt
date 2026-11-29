package com.dark.tool_neuron.service.inference

/**
 * Tracks active generation streams so an unexpected :inference process death
 * (OOM, LMK kill, native crash, or manual unbind) fails and closes every
 * open callbackFlow instead of hanging the UI forever.
 */
internal class ActiveGenerationRegistry {

    internal class Handle(
        val emitError: (String) -> Unit,
        val closeStream: () -> Unit,
    )

    private val lock = Any()
    private val active = linkedSetOf<Handle>()

    fun register(emitError: (String) -> Unit, closeStream: () -> Unit): Handle {
        val handle = Handle(emitError, closeStream)
        synchronized(lock) { active.add(handle) }
        return handle
    }

    fun unregister(handle: Handle): Boolean = synchronized(lock) { active.remove(handle) }

    fun activeCount(): Int = synchronized(lock) { active.size }

    fun failAll(reason: String) {
        val snapshot = synchronized(lock) {
            val copy = active.toList()
            active.clear()
            copy
        }
        snapshot.forEach { handle ->
            runCatching { handle.emitError(reason) }
            runCatching { handle.closeStream() }
        }
    }
}
