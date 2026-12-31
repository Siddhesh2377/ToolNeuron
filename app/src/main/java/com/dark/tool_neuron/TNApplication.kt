package com.dark.tool_neuron

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log
import com.dark.hxs_encryptor.BootIntegrity
import com.dark.tn_security.LogcatSink
import com.dark.tn_security.TnModule
import com.dark.tn_security.TnSecurity
import com.dark.tool_neuron.activity.MainActivity
import com.dark.tool_neuron.data.AccessibilityGuard
import com.dark.tool_neuron.data.AppLockObserver
import com.dark.tool_neuron.data.LegacyPlaintextMigrator
import com.dark.tool_neuron.data.NativeIntegrity
import com.dark.tool_neuron.data.SecurityManager
import com.dark.tool_neuron.data.SessionHolder
import com.dark.tool_neuron.plugin_host.PluginContainerHost
import com.dark.tool_neuron.service.inference.HxsTnSink
import com.dark.tool_neuron.service.inference.InferenceClient
import com.dark.networking.WebNative
import dagger.Lazy
import dagger.hilt.android.HiltAndroidApp
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject

@HiltAndroidApp
class TNApplication : Application() {

    @Inject lateinit var integrityLazy: Lazy<NativeIntegrity>
    @Inject lateinit var appLockObserverLazy: Lazy<AppLockObserver>
    @Inject lateinit var accessibilityGuardLazy: Lazy<AccessibilityGuard>
    @Inject lateinit var pluginContainerHostLazy: Lazy<PluginContainerHost>
    @Inject lateinit var securityLazy: Lazy<SecurityManager>
    @Inject lateinit var sessionLazy: Lazy<SessionHolder>

    override fun onCreate() {
        super.onCreate()

        // tn_security init runs FIRST so every subsequent boot step can emit
        // structured events through it. App process owns its own TnSecurity
        // instance distinct from the inference service's; service events
        // arrive over AIDL via InferenceClient.tnCallback.
        try {
            val crashDir = java.io.File(filesDir, "tn_security/crashes")
            TnSecurity.init(
                context = this,
                module = TnModule.TN_APP,
                crashDir = crashDir,
                installSignalHandlers = true,
            )
            TnSecurity.addSink(LogcatSink())
            TnSecurity.addSink(HxsTnSink(filesDir))
            // Replay any crash JSON left by a previous main-process death (signal
            // handlers wrote them but no sink saw the Crash event because the
            // process was already gone). Idempotent; safe on every cold start.
            try { TnSecurity.drainCrashFiles(crashDir) }
            catch (t: Throwable) { Log.w(TAG, "drainCrashFiles failed", t) }
        } catch (t: Throwable) {
            Log.e(TAG, "tn_security init failed in app process", t)
        }

        if (!isMainProcess()) {
            Log.i(TAG, "non-main process (${currentProcessName()}), skipping boot init")
            return
        }

        try { LegacyPlaintextMigrator.prepare(this) }
        catch (t: Throwable) { Log.w(TAG, "legacy plaintext scan failed", t) }

        // Install the bundled CA bundle + curl-impersonate Chrome116 profile
        // BEFORE any networking call can fire. http_execute in :networking
        // refuses to issue requests when no CA bundle is configured (fail-
        // closed TLS), so this must run early in the main-process boot
        // sequence. Idempotent via WebNative.ensureReady's caInstalled gate.
        try { WebNative.ensureReady(this) }
        catch (t: Throwable) { Log.e(TAG, "WebNative.ensureReady failed", t) }

        // Bind to :inference here (not MainActivity) so RAG / SD / STT calls
        // initiated by background work or by ViewModels constructed before the
        // first Activity don't time out on the 15 s ensureBound wait.
        // startForegroundService promotes the service to "started" state so
        // android:stopWithTask="true" in the manifest actually triggers
        // onTaskRemoved when the user swipes the app from recents — bind-only
        // services don't get that callback even with stopWithTask set.
        try {
            val svc = android.content.Intent(this, com.dark.tool_neuron.service.inference.InferenceService::class.java)
            androidx.core.content.ContextCompat.startForegroundService(this, svc)
        } catch (t: Throwable) { Log.e(TAG, "startForegroundService(:inference) failed", t) }
        try { InferenceClient.bind(this) }
        catch (t: Throwable) { Log.e(TAG, "InferenceClient.bind failed", t) }

        // Integrity signals are advisory: a false positive on an OEM or review
        // device must never terminate startup. Only log and downgrade features.
        try {
            val integrity = integrityLazy.get()
            val envReasons = integrity.scanProcessEnvironment()
            if (envReasons != BootIntegrity.FAIL_NONE) {
                Log.w(TAG, "environment integrity signal=$envReasons")
                softEnvReasons = envReasons
            }
            val outcome = integrity.bootVerify()
            if (!outcome.ok) {
                Log.w(TAG, "boot verify degraded reasons=${outcome.reasons}")
                softEnvReasons = softEnvReasons or outcome.reasons
            }
            if (!BootIntegrity.verifyHookBaselines()) {
                Log.w(TAG, "hook baseline mismatch detected")
                softEnvReasons = softEnvReasons or BootIntegrity.FAIL_INLINE_HOOK
            }
        } catch (t: Throwable) {
            Log.w(TAG, "integrity check failed; continuing", t)
        }

        try {
            val appLockObserver = appLockObserverLazy.get()
            appLockObserver.register()
        } catch (t: Throwable) {
            Log.w(TAG, "app lock observer init failed", t)
        }

        try {
            val accessibilityGuard = accessibilityGuardLazy.get()
            when (val a11y = accessibilityGuard.scan()) {
                is AccessibilityGuard.Result.SuspiciousAttached -> {
                    Log.w(TAG, "unknown a11y services attached: ${a11y.packages}")
                }
                else -> Unit
            }
        } catch (t: Throwable) {
            Log.w(TAG, "accessibility scan failed", t)
        }

        try { registerSecurityLifecycleCallbacks() }
        catch (t: Throwable) { Log.w(TAG, "security lifecycle init failed", t) }

        try { pluginContainerHostLazy.get() }
        catch (t: Throwable) { Log.w(TAG, "plugin host init failed", t) }
    }

    private fun registerSecurityLifecycleCallbacks() {
        val security = securityLazy.get()
        val session = sessionLazy.get()
        val startedActivities = AtomicInteger(0)
        val mainHandler = Handler(Looper.getMainLooper())
        val clearSession = Runnable {
            if (startedActivities.get() <= 0 && security.isLockEnabled) {
                session.clear()
            }
        }
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                mainHandler.removeCallbacks(clearSession)
                startedActivities.incrementAndGet()
            }

            override fun onActivityStopped(activity: Activity) {
                val remaining = startedActivities.decrementAndGet()
                if (remaining <= 0 && !activity.isChangingConfigurations && security.isLockEnabled) {
                    mainHandler.removeCallbacks(clearSession)
                    mainHandler.postDelayed(clearSession, 100L)
                }
            }

            override fun onActivityResumed(activity: Activity) {
                if (activity is MainActivity) return
                if (security.isLockEnabled && !session.active.value) {
                    val intent = Intent(activity, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    }
                    activity.startActivity(intent)
                    activity.finish()
                }
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }

    private fun isMainProcess(): Boolean = currentProcessName() == packageName

    private fun currentProcessName(): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return Application.getProcessName()
        }
        val pid = Process.myPid()
        val am = getSystemService(ACTIVITY_SERVICE) as? ActivityManager
        return am?.runningAppProcesses?.firstOrNull { it.pid == pid }?.processName ?: ""
    }

    companion object {
        private const val TAG = "TNApplication"

        @Volatile
        var softEnvReasons: Int = 0
            internal set
    }
}
