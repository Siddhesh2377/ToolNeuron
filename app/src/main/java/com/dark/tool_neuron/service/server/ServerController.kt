package com.dark.tool_neuron.service.server

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.util.Base64
import android.util.Log
import com.dark.native_server.BindMode
import com.dark.tool_neuron.data.AppPreferences
import com.dark.tool_neuron.model.ModelInfo
import com.dark.tool_neuron.model.enums.PathType
import com.dark.tool_neuron.model.enums.ProviderType
import com.dark.tool_neuron.repo.ModelRepository
import com.dark.tool_neuron.util.VlmPaths
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ServerController @Inject constructor(
    @ApplicationContext private val app: Context,
    private val prefs: AppPreferences,
    private val modelRepo: ModelRepository,
) {

    private val _state = MutableStateFlow<ServerState>(ServerState.Stopped)
    val state: StateFlow<ServerState> = _state.asStateFlow()

    private val _requestEvents = MutableStateFlow<List<ServerRequestEvent>>(emptyList())
    val requestEvents: StateFlow<List<ServerRequestEvent>> = _requestEvents.asStateFlow()

    val isRunning: Boolean get() = _state.value is ServerState.Running

    val isBusy: Boolean
        get() = _state.value is ServerState.Running ||
                _state.value is ServerState.Starting ||
                _state.value is ServerState.LoadingModel

    @Volatile private var stub: IRemoteServerService? = null
    @Volatile private var bound = false

    private val callback = object : IRemoteServerCallback.Stub() {
        override fun onStateChanged(snapshotJson: String) {
            applySnapshot(snapshotJson)
        }
        override fun onRequestEvent(eventJson: String) {
            val o = runCatching { JSONObject(eventJson) }.getOrNull() ?: return
            val evt = ServerRequestEvent(
                timestampMs = o.optLong("ts_ms"),
                method      = o.optString("method"),
                path        = o.optString("path"),
                status      = o.optInt("status"),
                durationMs  = o.optLong("duration_ms"),
                client      = o.optString("client"),
            )
            _requestEvents.update { existing -> (listOf(evt) + existing).take(MAX_EVENT_HISTORY) }
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val s = IRemoteServerService.Stub.asInterface(service)
            stub = s
            bound = true
            try {
                s.registerCallback(callback)
                applySnapshot(s.currentSnapshotJson())
            } catch (e: Exception) {
                Log.w(TAG, "register failed", e)
            }
            val queued = synchronized(pendingLock) {
                val copy = pendingActions.toList()
                pendingActions.clear()
                copy
            }
            queued.forEach { action -> action(s) }
        }
        override fun onServiceDisconnected(name: ComponentName?) {
            stub = null
            bound = false
            _state.value = ServerState.Stopped
            synchronized(pendingLock) { pendingActions.clear() }
            tryBind()
        }
        override fun onBindingDied(name: ComponentName?) {
            stub = null
            bound = false
            _state.value = ServerState.Stopped
            synchronized(pendingLock) { pendingActions.clear() }
            tryBind()
        }
        override fun onNullBinding(name: ComponentName?) {
            stub = null
            bound = false
            _state.value = ServerState.Failed("server service returned null binding")
            synchronized(pendingLock) { pendingActions.clear() }
        }
    }

    private val pendingLock = Any()
    private val pendingActions = mutableListOf<(IRemoteServerService) -> Unit>()

    init {
        tryBind()
    }

    private fun tryBind() {
        if (bound) return
        val intent = Intent(app, RemoteServerService::class.java)
        try {
            app.bindService(intent, connection, Context.BIND_AUTO_CREATE)
        } catch (e: Exception) {
            Log.e(TAG, "bind failed", e)
        }
    }

    fun start() {
        if (isBusy) return
        val installed = modelRepo.models.value
        val selectedChat = prefs.serverSelectedModelId.takeIf { it.isNotBlank() }
            ?.let { id -> installed.firstOrNull { it.id == id && it.providerType == ProviderType.GGUF } }
        val anyChat = installed.firstOrNull { it.providerType == ProviderType.GGUF }
        val primaryChat = selectedChat ?: anyChat

        val engines = buildEnginesCatalog(installed, primaryChat)
        if (engines.length() == 0) {
            _state.value = ServerState.Failed("install at least one chat / VLM / embedding / voice / image model before starting the server")
            return
        }

        _state.value = ServerState.Starting
        ensureBoundThen { s ->
            val cfg = JSONObject().apply {
                put("engines", engines)
                put("token", ensureToken())
                put("port", prefs.serverPort)
                put("bindMode", prefs.serverBindMode)
                put("webUiHtml", loadAsset("server_webui.html"))
                put("docsHtml", loadAsset("server_docs.html"))
            }
            try { s.start(cfg.toString()) }
            catch (e: Exception) {
                Log.e(TAG, "start failed", e)
                _state.value = ServerState.Failed(e.message ?: "start failed")
            }
        }
    }

    fun stop() {
        ensureBoundThen { s ->
            try { s.stop() } catch (e: Exception) { Log.w(TAG, "stop failed", e) }
        }
    }

    fun ensureToken(): String {
        val existing = prefs.serverToken
        if (existing.isNotBlank()) return existing
        val fresh = generateToken()
        prefs.serverToken = fresh
        return fresh
    }

    fun rotateToken(): String {
        val fresh = generateToken()
        prefs.serverToken = fresh
        stub?.let {
            try { it.rotateToken(fresh) } catch (_: Exception) {}
        }
        return fresh
    }

    fun currentToken(): String = prefs.serverToken

    fun selectedModelId(): String = prefs.serverSelectedModelId
    fun setSelectedModelId(modelId: String) { prefs.serverSelectedModelId = modelId }

    fun port(): Int = prefs.serverPort
    fun bindMode(): BindMode =
        runCatching { BindMode.valueOf(prefs.serverBindMode) }.getOrDefault(BindMode.ALL_INTERFACES)

    fun setPort(port: Int) { prefs.serverPort = port.coerceIn(1024, 65535) }
    fun setBindMode(mode: BindMode) { prefs.serverBindMode = mode.name }

    fun markConfigured() { prefs.serverConfigured = true }
    val isConfigured: Boolean get() = prefs.serverConfigured

    private fun buildEnginesCatalog(installed: List<ModelInfo>, primaryChat: ModelInfo?): JSONArray {
        val out = JSONArray()
        val modelsRoot = modelRepo.getModelsDir()
        val now = System.currentTimeMillis() / 1000

        installed.forEach { m ->
            if (m.pathType != PathType.FILE) return@forEach
            if (m.path.isBlank()) return@forEach
            when (m.providerType) {
                ProviderType.GGUF -> {
                    if (VlmPaths.isInsideVlmFolder(m.path, modelsRoot)) {
                        val mmproj = VlmPaths.colocatedMmproj(File(m.path))
                        if (mmproj != null) {
                            out.put(makeEntry(m, "vlm", now, mmprojPath = mmproj.absolutePath))
                            return@forEach
                        }
                    }
                    out.put(makeEntry(m, "gguf", now))
                }
                ProviderType.EMBEDDING -> out.put(makeEntry(m, "embedding", now))
                ProviderType.TTS -> out.put(makeEntry(m, "tts", now))
                ProviderType.STT -> out.put(makeEntry(m, "stt", now))
                ProviderType.IMAGE_GEN -> out.put(makeEntry(m, "image_gen", now))
                ProviderType.IMAGE_UPSCALER -> out.put(makeEntry(m, "image_upscaler", now))
            }
        }

        if (primaryChat != null) {
            for (i in 0 until out.length()) {
                val e = out.getJSONObject(i)
                if (e.optString("id") == primaryChat.id) {
                    e.put("primary", true)
                    break
                }
            }
        }
        return out
    }

    private fun makeEntry(model: ModelInfo, type: String, createdUnix: Long, mmprojPath: String? = null): JSONObject =
        JSONObject().apply {
            put("id", model.id)
            put("name", model.name)
            put("path", model.path)
            if (!mmprojPath.isNullOrBlank()) put("mmproj_path", mmprojPath)
            put("config_json", buildModelConfigJson(model.id))
            put("type", type)
            put("created", createdUnix)
        }

    private fun ensureBoundThen(block: (IRemoteServerService) -> Unit) {
        val s = stub
        if (s != null) {
            block(s)
            return
        }
        synchronized(pendingLock) {
            val boundNow = stub
            if (boundNow != null) {
                block(boundNow)
                return
            }
            pendingActions.add(block)
        }
        tryBind()
    }

    private fun applySnapshot(json: String?) {
        if (json.isNullOrBlank()) return
        val o = runCatching { JSONObject(json) }.getOrNull() ?: return
        val phase = o.optString("phase", "stopped")
        when (phase) {
            "stopped" -> {
                _state.value = ServerState.Stopped
                _requestEvents.value = emptyList()
            }
            "loading_model" -> {
                _state.value = ServerState.LoadingModel(
                    modelId = o.optString("modelId"),
                    modelName = o.optString("modelName"),
                )
            }
            "starting" -> _state.value = ServerState.Starting
            "running" -> {
                val info = ServerInfo(
                    host = o.optString("host"),
                    displayHost = o.optString("displayHost"),
                    lanHost = o.optString("lanHost").takeIf { it.isNotBlank() },
                    port = o.optInt("port"),
                    bindMode = runCatching { BindMode.valueOf(o.optString("bindMode")) }
                        .getOrDefault(BindMode.ALL_INTERFACES),
                    wifiActive = o.optBoolean("wifiActive"),
                )
                _state.value = ServerState.Running(
                    info = info,
                    modelId = o.optString("modelId"),
                    modelName = o.optString("modelName"),
                )
                drainAuditLog()
            }
            "failed" -> {
                _state.value = ServerState.Failed(o.optString("reason", "failed"))
            }
        }
    }

    private fun drainAuditLog() {
        val s = stub ?: return
        val raw = try { s.recentRequestEventsJson(MAX_EVENT_HISTORY) } catch (_: Exception) { return }
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return
        val seen = (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            ServerRequestEvent(
                timestampMs = o.optLong("ts_ms"),
                method      = o.optString("method"),
                path        = o.optString("path"),
                status      = o.optInt("status"),
                durationMs  = o.optLong("duration_ms"),
                client      = o.optString("client"),
            )
        }
        if (seen.isNotEmpty()) _requestEvents.value = seen
    }

    private fun buildModelConfigJson(modelId: String): String {
        val cfg = modelRepo.getConfig(modelId) ?: return "{}"
        val sb = StringBuilder(256).append('{')
        val loading = cfg.loadingParamsJson
        val inference = cfg.inferenceParamsJson
        if (loading != "{}" && loading.isNotBlank()) {
            val inner = loading.trim().removePrefix("{").removeSuffix("}")
            if (inner.isNotBlank()) sb.append(inner).append(',')
        }
        if (inference != "{}" && inference.isNotBlank()) {
            val inner = inference.trim().removePrefix("{").removeSuffix("}")
            if (inner.isNotBlank()) sb.append(inner)
        }
        if (sb.last() == ',') sb.deleteCharAt(sb.length - 1)
        sb.append('}')
        return sb.toString()
    }

    private fun loadAsset(name: String): String =
        try { app.assets.open(name).bufferedReader().use { it.readText() } }
        catch (_: Exception) { "" }

    private fun generateToken(): String {
        val raw = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val b64 = Base64.encodeToString(raw, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
        return "tn_sk_$b64"
    }

    companion object {
        private const val TAG = "ServerController"
        private const val MAX_EVENT_HISTORY = 100
    }
}
