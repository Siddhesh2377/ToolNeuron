package com.protree4ever.toolneuron.security

import com.protree4ever.toolneuron.hxs.HxsStore
import com.protree4ever.toolneuron.shim.AtomicShim.ToolResult
import java.security.MessageDigest

class AuditLogger(private val hxs: HxsStore) {

    fun logToolInvocation(toolName: String, arguments: String) {
        val argsHash = sha256(arguments).take(16)
        val entry = mapOf(
            "type" to "invocation",
            "tool" to toolName,
            "args_hash" to argsHash,
            "timestamp" to System.currentTimeMillis()
        )
        hxs.writeEncrypted("audit/tools/${System.currentTimeMillis()}", entry.toString())
    }

    fun logToolResult(toolName: String, result: ToolResult) {
        val status = when (result) {
            is ToolResult.Success -> "success"
            is ToolResult.Error -> "error:${result.message.take(64)}"
        }
        val entry = mapOf(
            "type" to "result",
            "tool" to toolName,
            "status" to status,
            "timestamp" to System.currentTimeMillis()
        )
        hxs.writeEncrypted("audit/tools/${System.currentTimeMillis()}", entry.toString())
    }

    private fun sha256(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        return digest.digest(input.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
