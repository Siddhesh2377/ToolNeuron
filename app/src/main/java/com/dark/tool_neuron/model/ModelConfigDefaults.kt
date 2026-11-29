package com.dark.tool_neuron.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import org.json.JSONObject

/**
 * Single source of truth for GGUF loading and sampling defaults shared between
 * ModelConfigScreen and InferenceService so opening and saving Model Config
 * never silently downgrades a model's runtime settings.
 */
object ModelConfigDefaults {
    // Loading
    const val CONTEXT_SIZE = 4096
    const val THREAD_MODE = 1 // 0 = Power saver, 1 = Balanced, 2 = Performance
    const val THREADS = 0     // 0 = auto (governed by threadMode)
    const val BATCH_SIZE = 512
    const val FLASH_ATTN = true
    const val USE_MMAP = true
    const val USE_MLOCK = false
    const val OP_OFFLOAD = true
    const val CACHE_TYPE_K = "q8_0"
    const val CACHE_TYPE_V = "q8_0"
    const val AUTO_THERMAL_MODE = false

    // Sampling — basic
    const val TEMPERATURE = 0.7f
    const val TOP_K = 40
    const val TOP_P = 0.9f
    const val MIN_P = 0.05f
    const val REPEAT_PENALTY = 1.1f
    const val MAX_TOKENS = 2048
    const val SEED = -1

    // Sampling — advanced
    const val MIROSTAT = 0
    const val MIROSTAT_TAU = 5.0f
    const val MIROSTAT_ETA = 0.1f
    const val FREQUENCY_PENALTY = 0.0f
    const val PRESENCE_PENALTY = 0.0f
    const val PENALTY_LAST_N = 64
    const val DRY_MULTIPLIER = 0.0f
    const val DRY_BASE = 1.75f
    const val DRY_ALLOWED_LENGTH = 2
    const val DRY_PENALTY_LAST_N = -1
    const val XTC_PROBABILITY = 0.0f
    const val XTC_THRESHOLD = 0.1f

    // Memory (KV)
    const val KV_WINDOW = 0
    const val KV_SINK = 4
    const val KV_EVICT_AT_FULL = true
}

data class GgufLoadOptions(
    val contextSize: Int = ModelConfigDefaults.CONTEXT_SIZE,
    val threadMode: Int = ModelConfigDefaults.THREAD_MODE,
    val threads: Int = ModelConfigDefaults.THREADS,
    val batchSize: Int = ModelConfigDefaults.BATCH_SIZE,
    val flashAttn: Boolean = ModelConfigDefaults.FLASH_ATTN,
    val useMmap: Boolean = ModelConfigDefaults.USE_MMAP,
    val useMlock: Boolean = ModelConfigDefaults.USE_MLOCK,
    val opOffload: Boolean = ModelConfigDefaults.OP_OFFLOAD,
    val cacheTypeK: String = ModelConfigDefaults.CACHE_TYPE_K,
    val cacheTypeV: String = ModelConfigDefaults.CACHE_TYPE_V,
    val autoThermalMode: Boolean = ModelConfigDefaults.AUTO_THERMAL_MODE,
) {
    companion object {
        private val VALID_CACHE_TYPES = setOf("f16", "q8_0", "q4_0")
        private val lenientJson = Json { ignoreUnknownKeys = true; isLenient = true }

        fun fromJson(config: JSONObject): GgufLoadOptions =
            fromJsonString(config.toString())

        fun fromJsonString(rawJson: String): GgufLoadOptions {
            if (rawJson.isBlank()) return GgufLoadOptions()
            val obj = runCatching {
                lenientJson.parseToJsonElement(rawJson) as? JsonObject
            }.getOrNull() ?: return GgufLoadOptions()

            fun intOpt(key: String, default: Int): Int =
                (obj[key] as? JsonPrimitive)?.intOrNull ?: default

            fun boolOpt(key: String, default: Boolean): Boolean =
                (obj[key] as? JsonPrimitive)?.booleanOrNull ?: default

            fun strOpt(key: String, default: String): String =
                (obj[key] as? JsonPrimitive)?.contentOrNull ?: default

            val rawK = strOpt("cacheTypeK", ModelConfigDefaults.CACHE_TYPE_K)
            val rawV = strOpt("cacheTypeV", ModelConfigDefaults.CACHE_TYPE_V)
            return GgufLoadOptions(
                contextSize = intOpt("contextSize", ModelConfigDefaults.CONTEXT_SIZE).coerceIn(256, 131_072),
                threadMode = intOpt("threadMode", ModelConfigDefaults.THREAD_MODE).coerceIn(0, 2),
                threads = intOpt("threads", ModelConfigDefaults.THREADS).coerceIn(0, 64),
                batchSize = intOpt("batchSize", ModelConfigDefaults.BATCH_SIZE).coerceIn(64, 4096),
                flashAttn = boolOpt("flashAttn", ModelConfigDefaults.FLASH_ATTN),
                useMmap = boolOpt("useMmap", ModelConfigDefaults.USE_MMAP),
                useMlock = boolOpt("useMlock", ModelConfigDefaults.USE_MLOCK),
                opOffload = boolOpt("opOffload", ModelConfigDefaults.OP_OFFLOAD),
                cacheTypeK = if (rawK in VALID_CACHE_TYPES) rawK else ModelConfigDefaults.CACHE_TYPE_K,
                cacheTypeV = if (rawV in VALID_CACHE_TYPES) rawV else ModelConfigDefaults.CACHE_TYPE_V,
                autoThermalMode = boolOpt("autoThermalMode", ModelConfigDefaults.AUTO_THERMAL_MODE),
            )
        }
    }
}
