package com.dark.tool_neuron.data

import android.util.Log
import com.dark.hxs.HexStorage
import com.dark.hxs_encryptor.HxsEncryptor
import java.io.File

object VaultCompatibility {

    fun openOrRebuild(
        storage: HexStorage,
        base: String,
        dek: ByteArray,
        userKey: ByteArray,
        encryptor: HxsEncryptor,
        legacyInfo: String? = null,
        tag: String = "VaultCompat",
    ): Boolean {
        if (storage.exists(base)) {
            if (storage.openEncrypted(base, dek, userKey, encryptor)) return true
            if (legacyInfo != null) {
                val legacyKey = runCatching {
                    encryptor.deriveKey(ikm = dek, salt = dek, info = legacyInfo)
                }.getOrNull()
                if (legacyKey != null && storage.openEncrypted(base, dek, legacyKey, encryptor)) {
                    Log.i(tag, "opened legacy vault at $base; keeping v1 key for this vault")
                    return true
                }
            }
            quarantine(base, tag)
        }
        File(base).mkdirs()
        return storage.createEncrypted(base, dek, userKey, encryptor)
    }

    private fun quarantine(base: String, tag: String) {
        val dir = File(base)
        if (!dir.exists()) return
        val backup = File(dir.parentFile, "${dir.name}.unreadable.${System.currentTimeMillis()}")
        if (dir.renameTo(backup)) {
            Log.w(tag, "vault at $base unreadable; preserved at ${backup.absolutePath}")
        } else {
            Log.w(tag, "vault at $base unreadable; quarantine rename failed, rebuilding")
            dir.deleteRecursively()
        }
    }
}
