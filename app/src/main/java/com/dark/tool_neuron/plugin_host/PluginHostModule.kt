package com.dark.tool_neuron.plugin_host

import android.content.Context
import com.dark.hxs.HexStorage
import com.dark.hxs_encryptor.HxsEncryptor
import com.dark.plugin_exc.PluginExecutor
import com.dark.plugin_exc.catalog.PluginCatalogClient
import com.dark.plugin_exc.ui.PluginContainerActivity
import com.dark.tool_neuron.data.AppKeyStore
import com.dark.tool_neuron.data.SecurityManager
import com.dark.tool_neuron.data.SessionHolder
import com.dark.tool_neuron.data.VaultCompatibility
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Qualifier
import javax.inject.Singleton

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class PluginStorage

@Module
@InstallIn(SingletonComponent::class)
object PluginHostModule {

    private const val USER_KEY_INFO = "tn.plugins.user_key.v2"

    @Provides
    @Singleton
    @PluginStorage
    fun providePluginStorage(
        @ApplicationContext context: Context,
        keyStore: AppKeyStore,
        encryptor: HxsEncryptor,
    ): HexStorage {
        val storage = HexStorage()
        val dir = File(context.filesDir, "plugin_store_v2").apply { mkdirs() }
        val basePath = dir.absolutePath

        val dek = keyStore.unwrapOrCreateDek()
        val signerHash = keyStore.installSignerHash()
        val userKey = encryptor.deriveKey(ikm = dek, salt = signerHash, info = USER_KEY_INFO)

        val opened = VaultCompatibility.openOrRebuild(
            storage = storage,
            base = basePath,
            dek = dek,
            userKey = userKey,
            encryptor = encryptor,
            tag = "PluginStorage",
        )
        if (!opened) throw SecurityException("Failed to open encrypted plugin_store_v2 vault")

        return storage
    }

    @Provides
    @Singleton
    fun providePluginExecutor(
        @ApplicationContext context: Context,
        @PluginStorage storage: HexStorage,
        prefs: com.dark.tool_neuron.data.AppPreferences,
    ): PluginExecutor = PluginExecutor(context, storage).apply {
        onnxExecutionProvider = prefs.pluginOnnxEp
    }

    @Provides
    @Singleton
    fun providePluginContainerHost(
        executor: PluginExecutor,
        security: SecurityManager,
        session: SessionHolder,
    ): PluginContainerHost = PluginContainerHost(executor, security, session).also {
        PluginContainerActivity.bind(it)
    }

    @Provides
    @Singleton
    fun providePluginCatalogClient(): PluginCatalogClient = PluginCatalogClient()

}

class PluginContainerHost internal constructor(
    override val executor: PluginExecutor,
    private val security: SecurityManager,
    private val session: SessionHolder,
) : PluginContainerActivity.Host {
    override fun onUserLeaveHint() {
        if (security.isLockEnabled && !session.isUserLeaveHintSuppressed()) {
            session.clear()
        }
    }
}
