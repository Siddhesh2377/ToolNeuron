package com.protree4ever.toolneuron.ui.tools

import com.protree4ever.toolneuron.auth.PolicyEngine
import com.protree4ever.toolneuron.shim.AtomicShim

class ToolSecurityGate(private val policyEngine: PolicyEngine) {

    enum class GateResult { ALLOWED, PIN_REQUIRED, DENIED }

    fun checkToolAccess(sessionToken: ByteArray): GateResult {
        return when {
            !policyEngine.isAllowed("tools.execute", sessionToken) -> GateResult.DENIED
            policyEngine.requiresReverify("tools.execute", sessionToken) -> GateResult.PIN_REQUIRED
            else -> GateResult.ALLOWED
        }
    }

    suspend fun requestToolApproval(
        toolName: String,
        sessionToken: ByteArray,
        onPinVerified: suspend () -> Unit,
        onApproved: suspend () -> Unit,
        onDenied: suspend () -> Unit
    ) {
        when (checkToolAccess(sessionToken)) {
            GateResult.DENIED -> onDenied()
            GateResult.PIN_REQUIRED -> {
                // Trigger PIN re-entry UI; on success call onPinVerified then re-check
                onPinVerified()
                if (checkToolAccess(sessionToken) == GateResult.ALLOWED) {
                    AtomicShim.approveTool(toolName, true)
                    onApproved()
                } else {
                    onDenied()
                }
            }
            GateResult.ALLOWED -> {
                AtomicShim.approveTool(toolName, true)
                onApproved()
            }
        }
    }
}
