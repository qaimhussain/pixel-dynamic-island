package com.example.dynamicisland

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.util.Log
import android.view.DisplayCutout
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlin.math.roundToInt

/**
 * Uses a two-window overlay architecture to eliminate WindowManager resize glitches:
 * 1. Draw window ([drawView]): full screen width, fixed max height, TOP|CENTER_HORIZONTAL,
 *    x=0, y=0, windowAnimations=0. NEVER resized or moved during expand/collapse/alerts.
 *    FLAG_NOT_TOUCHABLE is set while idle/compact so status bar pull-downs pass straight through.
 * 2. Touch window ([touchView]): transparent pill-sized hit target active ONLY while compact,
 *    handling tap-to-expand and long-press-to-open-app. Hidden when idle or expanded.
 */
class DynamicIslandService :
    AccessibilityService(),
    LifecycleOwner,
    SavedStateRegistryOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateRegistryController = SavedStateRegistryController.create(this)

    override val lifecycle: Lifecycle
        get() = lifecycleRegistry

    override val savedStateRegistry: SavedStateRegistry
        get() = savedStateRegistryController.savedStateRegistry

    private lateinit var windowManager: WindowManager
    private lateinit var keyguardManager: KeyguardManager
    private lateinit var powerManager: PowerManager
    private lateinit var chargingMonitor: ChargingMonitor
    private lateinit var flashlightMonitor: FlashlightMonitor
    private lateinit var ringerMonitor: RingerMonitor
    private lateinit var earbudsMonitor: EarbudsMonitor
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var dataStoreJob: Job? = null
    private var liveSettingsJob: Job? = null
    private var dreamingJob: Job? = null

    private var drawView: ComposeView? = null
    private var drawParams: WindowManager.LayoutParams? = null
    private var touchView: View? = null
    private var touchParams: WindowManager.LayoutParams? = null

    private var isLandscape by mutableStateOf(false)
    private var isScreenOn by mutableStateOf(true)
    private var isUnlocked by mutableStateOf(true)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val deferredSyncRunnable = Runnable {
        if (!lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.STARTED)) return@Runnable
        updateWindowVisibilityAndFlagsOnly()
    }

    // Populated strictly from DisplayCutout.getCutoutPath() bounds.
    private var idleWidthDp by mutableStateOf(PillSettings.DEFAULT_WIDTH_DP.dp)
    private var idleHeightDp by mutableStateOf(PillSettings.DEFAULT_HEIGHT_DP.dp)
    private var topOffsetDp by mutableStateOf(8.dp)
    private var settings = PillSettings()
    private var cutoutBounds: RectF? = null

    private val compactWidthDp: Dp = 150.dp
    private val minTopGapDp: Dp = 4.dp
    private val expandedHorizontalMarginDp: Dp = 32.dp
    private val expandedWidthDp: Dp = 260.dp
    private val expandedHeightDp: Dp = 88.dp
    private val expandedMediaWidthDp: Dp = 324.dp
    private val expandedMediaHeightDp: Dp = 174.dp
    private val maxExpandedHeightDp: Dp = 236.dp
    // Fixed draw window height includes largest possible expanded state + overshoot + top margin.
    private val fixedDrawWindowHeightDp: Dp = maxExpandedHeightDp + 72.dp

    private var lastVisibilityLog: String? = null
    private var receiversRegistered = false

    private val screenStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            // Keep SCREEN_ON / SCREEN_OFF receivers non-blocking: return immediately without IPC/layout work.
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    isScreenOn = false
                    isUnlocked = false
                    IslandStateController.markUnlocked(false)
                    if (IslandStateController.state == IslandState.EXPANDED) {
                        IslandStateController.collapse()
                    }
                    mainHandler.removeCallbacks(deferredSyncRunnable)
                    mainHandler.post(deferredSyncRunnable)
                }

                Intent.ACTION_SCREEN_ON -> {
                    isScreenOn = true
                    mainHandler.removeCallbacks(deferredSyncRunnable)
                    mainHandler.post(deferredSyncRunnable)
                    // One delayed recheck catches Pixel 8 face unlock clearing keyguard slightly after SCREEN_ON.
                    mainHandler.postDelayed(deferredSyncRunnable, 250L)
                }

                Intent.ACTION_USER_PRESENT,
                Intent.ACTION_USER_UNLOCKED -> {
                    isScreenOn = true
                    isUnlocked = true
                    IslandStateController.markUnlocked(true)
                    if (intent.action == Intent.ACTION_USER_PRESENT && IslandStateController.isDreaming) {
                        IslandStateController.markDreaming(false)
                    }
                    // Retry DataStore observation after Direct Boot unlock so persisted cat toggle is always loaded.
                    if (intent.action == Intent.ACTION_USER_UNLOCKED) {
                        runCatching { observeSettings() }.onFailure { Log.e(TAG, "observeSettings retry failed", it) }
                    }
                    mainHandler.removeCallbacks(deferredSyncRunnable)
                    mainHandler.post(deferredSyncRunnable)
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        savedStateRegistryController.performAttach()
        savedStateRegistryController.performRestore(null)
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
        windowManager = getSystemService(WindowManager::class.java)
        keyguardManager = getSystemService(KeyguardManager::class.java)
        powerManager = getSystemService(PowerManager::class.java)
        chargingMonitor = ChargingMonitor(this)
        flashlightMonitor = FlashlightMonitor(this)
        ringerMonitor = RingerMonitor(this)
        earbudsMonitor = EarbudsMonitor(this)
        settings = PillSettingsRepository.liveSettings.value
        isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        isScreenOn = powerManager.isInteractive
        isUnlocked = !keyguardManager.isKeyguardLocked
        IslandStateController.markUnlocked(isUnlocked)
        Log.d(TAG, "onCreate: unlocked=$isUnlocked interactive=$isScreenOn landscape=$isLandscape")
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        IslandStateController.markServiceRunning(true)
        lifecycleRegistry.currentState = Lifecycle.State.STARTED
        lifecycleRegistry.currentState = Lifecycle.State.RESUMED
        runCatching { observeSettings() }.onFailure { Log.e(TAG, "observeSettings failed", it) }
        runCatching { observeDreamState() }.onFailure { Log.e(TAG, "observeDreamState failed", it) }
        runCatching { registerScreenStateReceiver() }.onFailure { Log.e(TAG, "registerScreenStateReceiver failed", it) }
        // Start each feature monitor in isolation so one failure never kills the service.
        runCatching { chargingMonitor.start() }.onFailure { Log.e(TAG, "chargingMonitor.start failed", it) }
        runCatching { flashlightMonitor.start() }.onFailure { Log.e(TAG, "flashlightMonitor.start failed", it) }
        runCatching { ringerMonitor.start() }.onFailure { Log.e(TAG, "ringerMonitor.start failed", it) }
        runCatching { earbudsMonitor.start() }.onFailure { Log.e(TAG, "earbudsMonitor.start failed", it) }
        requestNotificationListenerRebindIfEnabled()
        isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        isScreenOn = powerManager.isInteractive
        isUnlocked = !keyguardManager.isKeyguardLocked
        IslandStateController.markUnlocked(isUnlocked)
        Log.d(TAG, "onServiceConnected: unlocked=$isUnlocked interactive=$isScreenOn landscape=$isLandscape")
        runCatching { syncWindows() }.onFailure { Log.e(TAG, "syncWindows failed", it) }
    }

    private fun requestNotificationListenerRebindIfEnabled() {
        runCatching {
            val expected = ComponentName(this, IslandNotificationListenerService::class.java)
            val enabled = Settings.Secure.getString(
                contentResolver,
                "enabled_notification_listeners"
            ).orEmpty()
            val isEnabled = enabled.split(':')
                .mapNotNull { ComponentName.unflattenFromString(it) }
                .any { it == expected }
            if (isEnabled) {
                NotificationListenerService.requestRebind(expected)
            }
        }.onFailure { Log.e(TAG, "requestRebind failed", it) }
    }

    private fun observeSettings() {
        dataStoreJob?.cancel()
        liveSettingsJob?.cancel()

        dataStoreJob = PillSettingsRepository.dataStoreFlow(this)
            .catch { err -> Log.e("PixelCat", "DATASTORE flow error (will retry on unlock)", err) }
            .onEach { persisted ->
                Log.d("PixelCat", "DATASTORE emit enablePixelCat=${persisted.enablePixelCat} style=${persisted.catStyle.name}")
                PillSettingsRepository.pushLive(persisted)
            }
            .launchIn(serviceScope)

        liveSettingsJob = PillSettingsRepository.liveSettings
            .onEach { updated ->
                settings = updated
                IslandStateController.applyFeatureToggles(updated)
                cutoutBounds?.let { updateCutoutDimensions(it) }
                updateTouchWindowLayout()
            }
            .launchIn(serviceScope)
    }

    private fun observeDreamState() {
        dreamingJob?.cancel()
        dreamingJob = IslandStateController.dreamingFlow
            .onEach { dreaming ->
                Log.d(TAG, "Dream state changed: dreaming=$dreaming")
                // Recompute fresh visibility & flags immediately when screen saver starts or stops.
                updateWindowVisibilityAndFlagsOnly()
            }
            .launchIn(serviceScope)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        isLandscape = newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE
        Log.d(TAG, "onConfigurationChanged: landscape=$isLandscape keyguardLocked=${keyguardManager.isKeyguardLocked}")
        if (isLandscape && IslandStateController.state == IslandState.EXPANDED) {
            IslandStateController.collapse()
        }
        syncWindows()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Intentionally empty: this service never reads screen content or events.
    }

    override fun onInterrupt() {
        Log.d(TAG, "onInterrupt")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        Log.d(TAG, "onUnbind")
        cleanup()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        Log.d(TAG, "onDestroy")
        cleanup()
        serviceScope.cancel()
        lifecycleRegistry.currentState = Lifecycle.State.DESTROYED
        super.onDestroy()
    }

    private fun cleanup() {
        IslandStateController.markServiceRunning(false)
        dataStoreJob?.cancel()
        liveSettingsJob?.cancel()
        dreamingJob?.cancel()
        mainHandler.removeCallbacks(deferredSyncRunnable)
        dataStoreJob = null
        liveSettingsJob = null
        dreamingJob = null
        runCatching { unregisterScreenStateReceiver() }.onFailure { Log.e(TAG, "unregisterScreenStateReceiver failed", it) }
        runCatching { chargingMonitor.stop() }.onFailure { Log.e(TAG, "chargingMonitor.stop failed", it) }
        runCatching { flashlightMonitor.stop() }.onFailure { Log.e(TAG, "flashlightMonitor.stop failed", it) }
        runCatching { ringerMonitor.stop() }.onFailure { Log.e(TAG, "ringerMonitor.stop failed", it) }
        runCatching { earbudsMonitor.stop() }.onFailure { Log.e(TAG, "earbudsMonitor.stop failed", it) }
        runCatching { removeWindows() }.onFailure { Log.e(TAG, "removeWindows failed", it) }
    }

    private fun registerScreenStateReceiver() {
        if (receiversRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_USER_UNLOCKED)
        }
        registerReceiver(screenStateReceiver, filter, RECEIVER_NOT_EXPORTED)
        receiversRegistered = true
    }

    private fun unregisterScreenStateReceiver() {
        if (!receiversRegistered) return
        runCatching { unregisterReceiver(screenStateReceiver) }
        receiversRegistered = false
    }

    // Lock-screen and fullscreen hiding temporarily disabled while diagnosing Pixel 8 face unlock.
    private fun hiddenReason(): String? = when {
        IslandStateController.isDreaming -> "dreaming"
        isLandscape -> "landscape"
        cutoutBounds == null -> "no_cutout"
        else -> null
    }

    private fun isOverlayHidden(): Boolean {
        val reason = hiddenReason()
        val key = reason ?: "visible:${IslandStateController.state.name}"
        if (key != lastVisibilityLog) {
            lastVisibilityLog = key
            if (reason != null) {
                Log.d(TAG, "HIDE reason=$reason keyguardLocked=${keyguardManager.isKeyguardLocked}")
            } else {
                Log.d(TAG, "SHOW state=${IslandStateController.state.name} keyguardLocked=${keyguardManager.isKeyguardLocked}")
            }
        }
        return reason != null
    }

    private fun syncWindows() {
        val cutout = readRealCutoutBounds()
        if (cutout != null) {
            cutoutBounds = cutout
            updateCutoutDimensions(cutout)
        }

        ensureDrawWindow()
        ensureTouchWindow()
        updateWindowVisibilityAndFlagsOnly()
    }

    /**
     * Reuses existing overlay windows without removing/re-adding or changing draw window size/position.
     * Refreshes fresh Keyguard state outside BroadcastReceiver.onReceive().
     */
    private fun updateWindowVisibilityAndFlagsOnly() {
        val freshUnlocked = !keyguardManager.isKeyguardLocked
        if (isUnlocked != freshUnlocked) {
            isUnlocked = freshUnlocked
            IslandStateController.markUnlocked(freshUnlocked)
        }
        val freshInteractive = powerManager.isInteractive
        if (isScreenOn != freshInteractive) {
            isScreenOn = freshInteractive
        }

        val hidden = isOverlayHidden()
        drawView?.let { dv ->
            val targetVis = if (hidden) View.INVISIBLE else View.VISIBLE
            if (dv.visibility != targetVis) {
                dv.visibility = targetVis
            }
        }
        updateDrawWindowFlagsOnly()
        updateTouchWindowLayout()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun ensureDrawWindow() {
        val existing = drawView
        if (existing != null && !existing.isAttachedToWindow) {
            Log.w(TAG, "Draw window detached; re-adding")
            removeWindows()
        }
        if (drawView != null) return

        val density = resources.displayMetrics.density
        val fixedHeightPx = (fixedDrawWindowHeightDp.value * density).roundToInt()

        val view = ComposeView(this).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setViewTreeLifecycleOwner(this@DynamicIslandService)
            setViewTreeSavedStateRegistryOwner(this@DynamicIslandService)

            setOnApplyWindowInsetsListener { _, insets ->
                val insetCutout = insets.displayCutout
                if (cutoutBounds == null && insetCutout != null) {
                    val realBounds = extractCutoutPathBounds(insetCutout)
                    if (realBounds != null) {
                        cutoutBounds = realBounds
                        updateCutoutDimensions(realBounds)
                        Log.d(TAG, "Cutout captured from view insets: $realBounds")
                        updateDrawWindowFlagsOnly()
                        updateTouchWindowLayout()
                    }
                }
                insets
            }

            // Collapse immediately if user taps outside the draw window while expanded.
            setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                    if (IslandStateController.state == IslandState.EXPANDED) {
                        IslandStateController.collapse()
                    }
                }
                false
            }

            setContent {
                val state = IslandStateController.state
                val content = IslandStateController.content
                val hidden = isOverlayHidden()
                val (targetExpandedWidth, targetExpandedHeight) = expandedSizeFor(content)

                // Update ONLY touch flags on state changes — NEVER resize or move draw window.
                LaunchedEffect(state, hidden) {
                    updateDrawWindowFlagsOnly()
                    updateTouchWindowLayout()
                }

                DynamicIslandPill(
                    state = state,
                    content = content,
                    isHidden = hidden,
                    isScreenOn = isScreenOn && isUnlocked,
                    topOffsetDp = topOffsetDp,
                    idleWidth = idleWidthDp,
                    idleHeight = idleHeightDp,
                    compactWidth = maxOf(compactWidthDp, idleWidthDp),
                    expandedWidth = targetExpandedWidth,
                    expandedHeight = targetExpandedHeight,
                    onTap = {
                        when (IslandStateController.state) {
                            IslandState.COMPACT -> IslandStateController.expand()
                            IslandState.EXPANDED -> IslandStateController.collapse()
                            IslandState.IDLE -> Unit
                        }
                    },
                    onLongPress = {
                        openSourceApp(IslandStateController.content)
                        IslandStateController.collapse()
                    },
                    onOutsideTap = {
                        if (IslandStateController.state == IslandState.EXPANDED) {
                            IslandStateController.collapse()
                        }
                    },
                    onAutoCollapse = {
                        IslandStateController.collapse()
                    }
                )
            }
        }

        // Fixed size, fixed position, zero animations — never mutated by updateViewLayout.
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            fixedHeightPx,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = 0
            y = 0
            windowAnimations = 0
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }

        drawView = view
        drawParams = params
        runCatching {
            windowManager.addView(view, params)
            Log.d(TAG, "Draw window added: MATCH_PARENTx$fixedHeightPx @ TOP|CENTER_HORIZONTAL (0,0)")
            view.requestApplyInsets()
        }.onFailure { error ->
            Log.e(TAG, "Draw window addView failed", error)
            drawView = null
            drawParams = null
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun ensureTouchWindow() {
        if (touchView != null) return

        val gestureDetector = GestureDetector(
            this,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean = true

                override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                    if (IslandStateController.state == IslandState.COMPACT) {
                        IslandStateController.expand()
                    }
                    return true
                }

                override fun onLongPress(e: MotionEvent) {
                    if (IslandStateController.state == IslandState.COMPACT) {
                        openSourceApp(IslandStateController.content)
                        IslandStateController.collapse()
                    }
                }
            }
        )

        val view = View(this).apply {
            visibility = View.GONE
            val swipeHandler = SwipeToSkipTouchHandler(this)
            setOnTouchListener { v, event ->
                val handledBySwipe = swipeHandler.onTouch(v, event)
                if (handledBySwipe) {
                    // Cancel any pending long press on the gesture detector when swiping horizontally.
                    val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                    gestureDetector.onTouchEvent(cancel)
                    cancel.recycle()
                    true
                } else {
                    gestureDetector.onTouchEvent(event)
                }
            }
        }

        val params = WindowManager.LayoutParams(
            1,
            1,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = 0
            y = 0
            windowAnimations = 0
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }

        touchView = view
        touchParams = params
        runCatching {
            windowManager.addView(view, params)
        }.onFailure { error ->
            Log.e(TAG, "Touch window addView failed", error)
            touchView = null
            touchParams = null
        }
    }

    /**
     * Updates ONLY WindowManager flags on the draw window — NEVER changes width, height, x, y, or gravity.
     */
    private fun updateDrawWindowFlagsOnly() {
        val view = drawView ?: return
        val params = drawParams ?: return
        if (!view.isAttachedToWindow) return

        val hidden = isOverlayHidden()
        val state = IslandStateController.state
        val drawShouldReceiveTouch = !hidden && state == IslandState.EXPANDED

        var newFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

        if (!drawShouldReceiveTouch) {
            newFlags = newFlags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        } else {
            newFlags = newFlags or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
        }

        if (params.flags != newFlags) {
            params.flags = newFlags
            runCatching {
                windowManager.updateViewLayout(view, params)
            }.onFailure { error ->
                Log.e(TAG, "updateDrawWindowFlagsOnly failed", error)
            }
        }
    }

    /**
     * Transparent touch target sized strictly to the compact pill.
     * Hidden (GONE + FLAG_NOT_TOUCHABLE) whenever idle, expanded, hidden, or showing a notification alert.
     */
    private fun updateTouchWindowLayout() {
        val view = touchView ?: return
        val params = touchParams ?: return
        if (!view.isAttachedToWindow) return

        val hidden = isOverlayHidden()
        val state = IslandStateController.state
        val shouldBeActive = !hidden && state == IslandState.COMPACT && cutoutBounds != null

        if (!shouldBeActive) {
            val disabledFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
            if (view.visibility != View.GONE || params.flags != disabledFlags) {
                view.visibility = View.GONE
                params.flags = disabledFlags
                runCatching { windowManager.updateViewLayout(view, params) }
            }
            return
        }

        val density = resources.displayMetrics.density
        val widthPx = (maxOf(compactWidthDp, idleWidthDp).value * density).roundToInt()
        val heightPx = (idleHeightDp.value * density).roundToInt()
        val topYPx = (topOffsetDp.value * density).roundToInt()
        val activeFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

        val changed = view.visibility != View.VISIBLE ||
            params.width != widthPx ||
            params.height != heightPx ||
            params.y != topYPx ||
            params.flags != activeFlags

        if (changed) {
            view.visibility = View.VISIBLE
            params.width = widthPx
            params.height = heightPx
            params.x = 0
            params.y = topYPx
            params.flags = activeFlags
            params.windowAnimations = 0
            runCatching { windowManager.updateViewLayout(view, params) }
        }
    }

    private fun openSourceApp(content: IslandContent?) {
        if (content == null) return
        val sent = runCatching {
            content.contentIntent?.send()
            content.contentIntent != null
        }.getOrDefault(false)

        if (!sent) {
            val pkg = content.sourcePackage ?: return
            val launchIntent = packageManager.getLaunchIntentForPackage(pkg)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            } ?: return
            runCatching { startActivity(launchIntent) }
        }
    }

    private fun expandedSizeFor(content: IslandContent?): Pair<Dp, Dp> {
        val density = resources.displayMetrics.density
        val screenWidthDp = (windowManager.currentWindowMetrics.bounds.width() / density).dp
        val maxExpandedWidth = (screenWidthDp - expandedHorizontalMarginDp).coerceAtLeast(160.dp)
        return when {
            content?.media != null -> minOf(expandedMediaWidthDp, maxExpandedWidth) to expandedMediaHeightDp
            content?.call != null -> minOf(288.dp, maxExpandedWidth) to 112.dp
            content?.timer != null -> {
                val height = if (content.timer.actions.isNotEmpty()) 104.dp else 72.dp
                minOf(296.dp, maxExpandedWidth) to height
            }
            content?.flashlight != null -> {
                val height = if (content.flashlight.maxStrengthLevel > 1) maxExpandedHeightDp else 76.dp
                val width = if (content.flashlight.maxStrengthLevel > 1) 184.dp else 220.dp
                minOf(width, maxExpandedWidth) to height
            }
            else -> minOf(expandedWidthDp, maxExpandedWidth) to expandedHeightDp
        }
    }

    private fun updateCutoutDimensions(cutout: RectF) {
        val density = resources.displayMetrics.density
        val cameraDiameterDp = maxOf(cutout.width(), cutout.height()) / density
        val defaultHeightDp = (cameraDiameterDp + 4f).coerceIn(PillSettings.HEIGHT_RANGE_DP)
        idleWidthDp = settings.widthDp.dp
        idleHeightDp = if (settings.heightDp == PillSettings.DEFAULT_HEIGHT_DP) {
            defaultHeightDp.dp
        } else {
            settings.heightDp.dp
        }
        val minTopGapPx = (minTopGapDp.value * density).roundToInt()
        val idleHeightPx = (idleHeightDp.value * density).roundToInt()
        val verticalOffsetPx = (settings.verticalOffsetDp * density).roundToInt()
        val topYPx = (cutout.centerY() - (idleHeightPx / 2f) + verticalOffsetPx)
            .roundToInt()
            .coerceAtLeast(minTopGapPx)
        topOffsetDp = (topYPx / density).dp
    }

    private fun readRealCutoutBounds(): RectF? {
        val cutout = windowManager.currentWindowMetrics.windowInsets.displayCutout ?: return null
        return extractCutoutPathBounds(cutout)
    }

    private fun extractCutoutPathBounds(cutout: DisplayCutout): RectF? {
        val path = cutout.cutoutPath
        if (path != null && !path.isEmpty) {
            val bounds = RectF()
            path.computeBounds(bounds, true)
            if (!bounds.isEmpty) {
                return bounds
            }
        }
        val topRect = cutout.boundingRectTop
        if (!topRect.isEmpty) return RectF(topRect)
        val firstTop = cutout.boundingRects.firstOrNull { !it.isEmpty && it.top <= it.height() * 2 }
        return firstTop?.let { RectF(it) }
    }

    private fun removeWindows() {
        touchView?.let { view -> runCatching { windowManager.removeView(view) } }
        touchView = null
        touchParams = null
        drawView?.let { view -> runCatching { windowManager.removeView(view) } }
        drawView = null
        drawParams = null
    }

    companion object {
        private const val TAG = "DynamicIsland"
    }
}
