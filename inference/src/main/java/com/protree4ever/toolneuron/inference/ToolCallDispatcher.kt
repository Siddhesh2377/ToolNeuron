package com.protree4ever.toolneuron.inference

import com.protree4ever.toolneuron.shim.AtomicShim
import com.protree4ever.toolneuron.shim.AtomicShim.ToolResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import org.json.JSONArray
import org.json.JSONObject

class ToolCallDispatcher(
    private val auditLogger: AuditLogger,
    private val rateLimiter: ToolRateLimiter,
    private val maxToolCallsPerTurn: Int = 5
) {
    private val toolCallPattern = Regex("""\{"tool_calls"\s*:\s*\[.*?\]\}""", RegexOption.DOT_MATCHES_ALL)

    suspend fun processStreamWithTools(
        tokenFlow: Flow<String>,
        onToolResult: suspend (String, ToolResult) -> Unit
    ): Flow<String> = flow {
        val buffer = StringBuilder()
        var toolCallCount = 0

        tokenFlow.collect { chunk ->
            buffer.append(chunk)
            emit(chunk)

            val match = toolCallPattern.find(buffer)
            if (match != null && toolCallCount < maxToolCallsPerTurn) {
                val callsJson = match.value
                buffer.deleteRange(match.range.first, match.range.last + 1)

                val calls = parseToolCalls(callsJson)
                for (call in calls) {
                    if (!rateLimiter.tryAcquire(call.name)) {
                        onToolResult(call.id, ToolResult.Error("Rate limit exceeded"))
                        continue
                    }

                    auditLogger.logToolInvocation(call.name, call.arguments)
                    val result = AtomicShim.executeTool(call.name, call.arguments)
                    auditLogger.logToolResult(call.name, result)
                    onToolResult(call.id, result)
                    toolCallCount++
                }
            }
        }
    }

    private fun parseToolCalls(json: String): List<ToolCall> = try {
        val obj = JSONObject(json)
        val arr = obj.getJSONArray("tool_calls")
        (0 until arr.length()).map { i ->
            val c = arr.getJSONObject(i)
            ToolCall(
                id = c.optString("id", "call_$i"),
                name = c.getString("function").let { 
                    JSONObject(it).getString("name") 
                },
                arguments = c.getString("function").let { 
                    JSONObject(it).optString("arguments", "{}") 
                }
            )
        }
    } catch (e: Exception) {
        emptyList()
    }

    data class ToolCall(val id: String, val name: String, val arguments: String)
}
