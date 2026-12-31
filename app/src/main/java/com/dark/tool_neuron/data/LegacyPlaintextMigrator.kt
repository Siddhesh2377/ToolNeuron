package com.dark.tool_neuron.data

import android.content.Context
import android.util.Log
import com.dark.hxs.HexStorage
import com.dark.hxs.HxsRecord
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Reads pre-v2 plaintext HXS vaults once, before any encrypted vault opens.
 * The HXS native manifest is process-global, so reading legacy vaults later
 * would clobber the state of already-open encrypted vaults.
 */
object LegacyPlaintextMigrator {
    private const val TAG = "LegacyMigrator"

    private val prepared = AtomicBoolean(false)
    @Volatile private var pendingChats: List<HxsRecord> = emptyList()
    @Volatile private var pendingMessages: List<HxsRecord> = emptyList()
    @Volatile private var pendingDocs: List<HxsRecord> = emptyList()

    fun prepare(context: Context) {
        if (!prepared.compareAndSet(false, true)) return
        pendingChats = readPlaintext(context, "chat_store", "chats")
        pendingMessages = readPlaintext(context, "chat_store", "messages")
        pendingDocs = readPlaintext(context, "chat_documents", "chat_documents")
        if (pendingChats.isNotEmpty() || pendingMessages.isNotEmpty() || pendingDocs.isNotEmpty()) {
            Log.i(
                TAG,
                "found legacy plaintext data: chats=${pendingChats.size} " +
                    "messages=${pendingMessages.size} docs=${pendingDocs.size}",
            )
        }
    }

    fun hasPendingChats(): Boolean = pendingChats.isNotEmpty() || pendingMessages.isNotEmpty()

    fun takeChats(): List<HxsRecord> {
        val out = pendingChats
        pendingChats = emptyList()
        return out
    }

    fun takeMessages(): List<HxsRecord> {
        val out = pendingMessages
        pendingMessages = emptyList()
        return out
    }

    fun hasPendingDocs(): Boolean = pendingDocs.isNotEmpty()

    fun takeDocs(): List<HxsRecord> {
        val out = pendingDocs
        pendingDocs = emptyList()
        return out
    }

    private fun readPlaintext(context: Context, dirName: String, collection: String): List<HxsRecord> {
        return try {
            val dir = File(context.filesDir, dirName)
            if (!dir.isDirectory) return emptyList()
            val base = dir.absolutePath
            val legacy = HexStorage()
            try {
                if (!legacy.exists(base)) return emptyList()
                if (!legacy.openPlaintext(base)) return emptyList()
                legacy.getAll(collection)
            } finally {
                runCatching { legacy.close() }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "failed reading legacy $dirName/$collection", t)
            emptyList()
        }
    }
}
