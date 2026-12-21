package com.nuvio.tv.ui.components

import android.app.ActivityManager
import android.content.Context
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.concurrent.Executors

internal object LaunchAnimationGpu {

    private const val TAG = "LaunchAnimationGpu"
    private const val PREFERENCES = "launch_animation"
    private const val KEY_SURFACE_STARTED = "surface_started"
    private const val KEY_SURFACE_DISABLED = "surface_disabled"
    private const val LOW_MEMORY_BYTES = 2_560L * 1024 * 1024
    internal const val FINISH_SETTLE_DELAY_MS = 1_500L
    private val UtgardRenderer = Regex("""Mali-[234]\d0""", RegexOption.IGNORE_CASE)

    // Lock order: never acquire ioLock while holding stateLock. Only stateLock alone or ioLock -> stateLock.
    private val stateLock = Any()
    private val ioLock = Any()

    private var nextSession = 0L
    private var activeSessionId = 0L
    private val endedSessions = HashSet<Long>()
    private var pendingFinishRunnable: Runnable? = null

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val finishExecutor by lazy {
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "LaunchAnimationPrefs").apply { isDaemon = true }
        }
    }

    private val defaultScheduleFinish: (Runnable, Long) -> Unit = { runnable, delayMs ->
        mainHandler.postDelayed(runnable, delayMs)
    }
    private val defaultCancelFinish: (Runnable) -> Unit = { runnable ->
        mainHandler.removeCallbacks(runnable)
    }
    private val defaultRunFinishIo: (Runnable) -> Unit = { runnable ->
        finishExecutor.execute(runnable)
    }

    internal var scheduleFinish: (Runnable, Long) -> Unit = defaultScheduleFinish
    internal var cancelFinish: (Runnable) -> Unit = defaultCancelFinish
    internal var runFinishIo: (Runnable) -> Unit = defaultRunFinishIo

    @Volatile
    private var surfaceSupported: Boolean? = null

    fun surfaceSupported(context: Context): Boolean = surfaceSupported ?: evaluateSurfaceSupported(context).also {
        surfaceSupported = it
    }

    internal fun evaluateSurfaceSupported(
        context: Context,
        sdkInt: Int = Build.VERSION.SDK_INT,
        lowMemory: () -> Boolean = { isLowMemoryDevice(context) },
        rendererQuery: () -> String? = ::renderer
    ): Boolean {
        val appContext = context.applicationContext ?: context
        val preferences = appContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        synchronized(ioLock) {
            if (preferences.getBoolean(KEY_SURFACE_STARTED, false)) {
                preferences.edit()
                    .putBoolean(KEY_SURFACE_DISABLED, true)
                    .putBoolean(KEY_SURFACE_STARTED, false)
                    .commit()
            }
        }
        return if (preferences.getBoolean(KEY_SURFACE_DISABLED, false)) {
            Log.i(TAG, "surface=false after an unfinished surface splash")
            false
        } else if (sdkInt <= Build.VERSION_CODES.P) {
            Log.i(TAG, "sdk=$sdkInt surface=false")
            false
        } else if (lowMemory()) {
            false
        } else {
            val renderer = rendererQuery()
            (renderer != null && !UtgardRenderer.containsMatchIn(renderer)).also {
                Log.i(TAG, "renderer=$renderer surface=$it")
            }
        }
    }

    internal fun isLowMemoryDevice(context: Context): Boolean {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        if (manager == null) {
            Log.i(TAG, "activityManager=null surface=false")
            return true
        }
        val info = ActivityManager.MemoryInfo().also(manager::getMemoryInfo)
        val lowMemory = manager.isLowRamDevice || info.totalMem in 1 until LOW_MEMORY_BYTES
        if (lowMemory) {
            Log.i(TAG, "lowRam=${manager.isLowRamDevice} totalMemMb=${info.totalMem / (1024 * 1024)} surface=false")
        }
        return lowMemory
    }

    fun nextSessionId(): Long = synchronized(stateLock) { ++nextSession }

    fun markSurfaceStarted(context: Context, sessionId: Long): Boolean {
        val appContext = context.applicationContext ?: context
        val previousPending = synchronized(stateLock) {
            if (endedSessions.remove(sessionId)) return false
            activeSessionId = sessionId
            pendingFinishRunnable.also { pendingFinishRunnable = null }
        }
        if (previousPending != null) {
            cancelFinish(previousPending)
        }
        var stalePending: Runnable? = null
        val armed = synchronized(ioLock) {
            val stillCurrent = synchronized(stateLock) {
                if (activeSessionId != sessionId || sessionId in endedSessions) {
                    endedSessions.remove(sessionId)
                    false
                } else {
                    true
                }
            }
            if (!stillCurrent) return@synchronized false

            val preferences = appContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            preferences.edit().putBoolean(KEY_SURFACE_STARTED, true).commit()
            val shouldRollback = synchronized(stateLock) {
                sessionId in endedSessions || activeSessionId != sessionId
            }
            if (shouldRollback) {
                preferences.edit().putBoolean(KEY_SURFACE_STARTED, false).commit()
                stalePending = synchronized(stateLock) {
                    endedSessions.remove(sessionId)
                    if (activeSessionId == sessionId) {
                        activeSessionId = 0L
                        pendingFinishRunnable.also { pendingFinishRunnable = null }
                    } else {
                        null
                    }
                }
                false
            } else {
                true
            }
        }
        if (stalePending != null) {
            cancelFinish(stalePending)
        }
        return armed
    }

    fun scheduleSurfaceFinished(context: Context, sessionId: Long) {
        val appContext = context.applicationContext ?: context
        val finishRunnable = Runnable {
            runFinishIo(Runnable { completeSurfaceFinished(appContext, sessionId) })
        }
        val previousPending: Runnable?
        val isCurrent: Boolean
        synchronized(stateLock) {
            endedSessions.add(sessionId)
            isCurrent = activeSessionId == sessionId
            previousPending = if (isCurrent) {
                pendingFinishRunnable.also { pendingFinishRunnable = finishRunnable }
            } else {
                null
            }
        }
        if (previousPending != null) {
            cancelFinish(previousPending)
        }
        if (isCurrent) {
            scheduleFinish(finishRunnable, FINISH_SETTLE_DELAY_MS)
        }
    }

    private fun completeSurfaceFinished(context: Context, sessionId: Long) {
        synchronized(ioLock) {
            val isCurrent = synchronized(stateLock) { activeSessionId == sessionId }
            if (!isCurrent) return
            context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_SURFACE_STARTED, false)
                .commit()
            synchronized(stateLock) {
                if (activeSessionId == sessionId) {
                    activeSessionId = 0L
                    pendingFinishRunnable = null
                    endedSessions.remove(sessionId)
                }
            }
        }
    }

    internal fun resetForTest() {
        surfaceSupported = null
        synchronized(stateLock) {
            nextSession = 0L
            activeSessionId = 0L
            endedSessions.clear()
            pendingFinishRunnable = null
        }
        scheduleFinish = defaultScheduleFinish
        cancelFinish = defaultCancelFinish
        runFinishIo = defaultRunFinishIo
    }

    private fun renderer(): String? {
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (display == EGL14.EGL_NO_DISPLAY) return null
        val version = IntArray(2)
        if (!EGL14.eglInitialize(display, version, 0, version, 1)) return null
        var context: EGLContext = EGL14.EGL_NO_CONTEXT
        var surface: EGLSurface = EGL14.EGL_NO_SURFACE
        return try {
            val configs = arrayOfNulls<EGLConfig>(1)
            val count = IntArray(1)
            val configAttributes = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_NONE
            )
            if (!EGL14.eglChooseConfig(display, configAttributes, 0, configs, 0, 1, count, 0) || count[0] == 0) {
                return null
            }
            val config = configs[0] ?: return null
            context = EGL14.eglCreateContext(
                display, config, EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0
            )
            if (context == EGL14.EGL_NO_CONTEXT) return null
            surface = EGL14.eglCreatePbufferSurface(
                display, config, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0
            )
            if (surface == EGL14.EGL_NO_SURFACE) return null
            if (!EGL14.eglMakeCurrent(display, surface, surface, context)) return null
            GLES20.glGetString(GLES20.GL_RENDERER)
        } catch (e: Exception) {
            Log.w(TAG, "GPU query failed", e)
            null
        } finally {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
            if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
            EGL14.eglReleaseThread()
        }
    }
}
