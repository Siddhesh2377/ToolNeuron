package com.protree4ever.toolneuron.shim

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

object AtomicShim {

    private var initialized = false
    private var featuresEnabled = false
    private var toolsEnabled = false

    // ── Native Declarations ───────────────────────────────────────────

    private external fun nativeConfigure(
        turboquant: Boolean, tqLevel: Int,
        mtp: Boolean, memoryBudgetMb: Int,
        enableFeatures: Boolean
    )

    private external fun nativeApplyTurboQuant(kvCachePtr: Long, numEntries: Long, level: Int)
    private external fun nativeVerifyMtp(logitsPtr: Long, proposedTokens: IntArray, numProposals: Int, vocabSize: Int, temperature: Float): Int
    private external fun nativeShouldSwapExpert(expertSizeBytes: Long): Boolean
    private external fun nativeGetStorageThroughput(): Int
    private external fun nativeEnableTools(enabled: Boolean, mcpEnabled: Boolean, mcpUrl: String?)
    private external fun nativeExecuteTool(toolName: String, argsJson: String): String
    private external fun nativeListTools(): String
    private external fun nativeApproveTool(toolName: String, approved: Boolean)
    private external fun nativeIsHmpAvailable(): Boolean
    private external fun nativeGetCoreCount(bigCores: Boolean): Int

    // ── Initialization ────────────────────────────────────────────────

    fun initialize() {
        if (initialized) return
        System.loadLibrary("atomic_shim")
        initialized = true
    }

    fun configure(
        turboquant: Boolean = false,
        tqLevel: Int = 3,
        mtp: Boolean = false,
        memoryBudgetMb: Int = 0,
        enableFeatures: Boolean = true
    ) {
        check(initialized) { "AtomicShim not initialized" }
        featuresEnabled = enableFeatures
        nativeConfigure(turboquant, tqLevel, mtp, memoryBudgetMb, enableFeatures)
    }

    // ── TurboQuant ────────────────────────────────────────────────────

    fun applyTurboQuant(kvCachePtr: Long, numEntries: Long, level: Int = 3) {
        if (!featuresEnabled || kvCachePtr == 0L || numEntries <= 0) return
        nativeApplyTurboQuant(kvCachePtr, numEntries, level)
    }

    // ── MTP Verification ─────────────────────────────────────────────

    fun verifyMtp(
        logitsPtr: Long,
        proposedTokens: IntArray,
        vocabSize: Int,
        temperature: Float = 0.7f
    ): Int {
        if (!featuresEnabled || logitsPtr == 0L || proposedTokens.isEmpty()) return -1
        return nativeVerifyMtp(logitsPtr, proposedTokens, proposedTokens.size, vocabSize, temperature)
    }

    // ── Memory Budget ─────────────────────────────────────────────────

    fun shouldSwapExpert(expertSizeBytes: Long): Boolean {
        if (!featuresEnabled) return true
        return nativeShouldSwapExpert(expertSizeBytes)
    }

    fun getStorageThroughputMbps(): Int = nativeGetStorageThroughput()

    // ── Tool Calling ──────────────────────────────────────────────────

    fun enableTools(enabled: Boolean, mcpEnabled: Boolean = false, mcpUrl: String? = null) {
        check(initialized) { "AtomicShim not initialized" }
        toolsEnabled = enabled
        nativeEnableTools(enabled, mcpEnabled, mcpUrl)
    }

    suspend fun executeTool(toolName: String, argsJson: String): ToolResult =
        withContext(Dispatchers.Default) {
            val raw = nativeExecuteTool(toolName, argsJson)
            ToolResult.parse(raw)
        }

    fun listTools(): List<ToolInfo> {
        val json = JSONArray(nativeListTools())
        return (0 until json.length()).map { i ->
            val obj = json.getJSONObject(i)
            ToolInfo(
                name = obj.getString("name"),
                description = obj.getString("description"),
                requiresNetwork = obj.getBoolean("requires_network"),
                approved = obj.getBoolean("approved")
            )
        }
    }

    fun approveTool(toolName: String, approved: Boolean) {
        nativeApproveTool(toolName, approved)
    }

    // ── Hardware Info ─────────────────────────────────────────────────

    fun isHmpAvailable(): Boolean = nativeIsHmpAvailable()
    fun getBigCoreCount(): Int = nativeGetCoreCount(true)
    fun getLittleCoreCount(): Int = nativeGetCoreCount(false)

    // ── Data Classes ──────────────────────────────────────────────────

    data class ToolInfo(
        val name: String,
        val description: String,
        val requiresNetwork: Boolean,
        val approved: Boolean
    )

    sealed class ToolResult {
        data class Success(val data: JSONObject) : ToolResult()
        data class Error(val message: String) : ToolResult()

        companion object {
            fun parse(json: String): ToolResult = try {
                val obj = JSONObject(json)
                if (obj.has("error")) Error(obj.getString("error"))
                else Success(obj)
            } catch (e: Exception) {
                Error("Failed to parse tool result: ${e.message}")
            }
        }
    }
}
