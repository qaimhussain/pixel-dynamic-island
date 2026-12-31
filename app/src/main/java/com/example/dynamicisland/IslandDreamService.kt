package com.example.dynamicisland

import android.os.SystemClock
import android.service.dreams.DreamService
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import kotlinx.coroutines.delay
import kotlin.math.roundToInt
import kotlin.random.Random

private const val DREAM_FADE_IN_MS = 1_500
private const val DREAM_DRIFT_INTERVAL_MS = 60_000L
private const val DREAM_DRIFT_TRANSITION_MS = 16_000
private const val DREAM_DRIFT_MAX_DP = 24
private const val DREAM_MAX_ACTIVE_MS = 30 * 60 * 1_000L // 30 minutes
private const val DREAM_LOW_BRIGHTNESS = 0.05f

/**
 * Pure-black, burn-in-safe charging screen saver showing the calm 32x24 pixel cat
 * in a small center area (~240x200dp) with slow max-24dp drift, Male/Female bow tie style,
 * gentle music-vibe moves synced to smoothed Visualizer bass (or 90 BPM fallback),
 * and optional interactive dim music controls below (album art at 40% alpha).
 *
 * - Hides the Dynamic Island overlay completely while dreaming; restores on stop/unlock.
 * - Fades in over 1.5s.
 * - Very slow drift (max +/-24dp) every 60s for burn-in safety.
 * - Low window brightness set in code.
 * - After 30 minutes: fades to pure black, releases Visualizer, stops all animations.
 */
class IslandDreamService :
    DreamService(),
    LifecycleOwner,
    SavedStateRegistryOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateRegistryController = SavedStateRegistryController.create(this)
    private var dreamActive by mutableStateOf(false)
    private var activeBeatMonitor: AudioBeatMonitor? = null

    override val lifecycle: Lifecycle
        get() = lifecycleRegistry

    override val savedStateRegistry: SavedStateRegistry
        get() = savedStateRegistryController.savedStateRegistry

    override fun onCreate() {
        super.onCreate()
        savedStateRegistryController.performAttach()
        savedStateRegistryController.performRestore(null)
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
        // Warm cached sprite bitmaps off the main thread immediately so dream open doesn't jank.
        val style = PillSettingsRepository.liveSettings.value.catStyle
        DreamBitmapCache.preloadAsync(dimMode = true, catStyle = style)
        activeBeatMonitor = AudioBeatMonitor(applicationContext)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = true
        isFullscreen = true
        isScreenBright = false

        // Keep OLED brightness very low in code for night-stand charging safety.
        window?.attributes = window?.attributes?.apply {
            screenBrightness = DREAM_LOW_BRIGHTNESS
        }

        val view = ComposeView(this).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setViewTreeLifecycleOwner(this@IslandDreamService)
            setViewTreeSavedStateRegistryOwner(this@IslandDreamService)
            setContent {
                ChargingDreamContent(
                    dreamActive = dreamActive,
                    beatMonitor = activeBeatMonitor,
                )
            }
        }
        setContentView(view)
    }

    override fun onDreamingStarted() {
        super.onDreamingStarted()
        dreamActive = true
        IslandStateController.markDreaming(true)
        lifecycleRegistry.currentState = Lifecycle.State.STARTED
        lifecycleRegistry.currentState = Lifecycle.State.RESUMED
    }

    override fun onDreamingStopped() {
        releaseFast()
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
        super.onDreamingStopped()
    }

    override fun onDetachedFromWindow() {
        releaseFast()
        lifecycleRegistry.currentState = Lifecycle.State.DESTROYED
        super.onDetachedFromWindow()
    }

    override fun onDestroy() {
        releaseFast()
        super.onDestroy()
    }

    private fun releaseFast() {
        dreamActive = false
        IslandStateController.markDreaming(false)
        // Asynchronous off-main release returns immediately during power-button wake.
        activeBeatMonitor?.release()
    }
}

@Composable
private fun ChargingDreamContent(
    dreamActive: Boolean,
    beatMonitor: AudioBeatMonitor?,
) {
    val context = LocalContext.current
    val persistedSettings by remember(context) {
        PillSettingsRepository.dataStoreFlow(context)
    }.collectAsState(initial = PillSettingsRepository.liveSettings.value)
    val catStyle = persistedSettings.catStyle

    var fadedIn by remember { mutableStateOf(false) }
    var timedOut by remember { mutableStateOf(false) }
    var driftTargetDp by remember { mutableStateOf(Offset.Zero) }

    val media = IslandStateController.content?.media
    val isActive = dreamActive && !timedOut
    val isMusicPlaying = media != null && media.isPlaying && isActive
    val isMusicPaused = media != null && !media.isPlaying && isActive
    // Start Visualizer strictly after USER_PRESENT (never on lock screen) and off main thread.
    val allowVisualizer = isMusicPlaying && IslandStateController.isUnlocked

    LaunchedEffect(allowVisualizer, beatMonitor) {
        beatMonitor?.setActive(allowVisualizer)
    }
    DisposableEffect(beatMonitor) {
        onDispose { beatMonitor?.release() }
    }

    LaunchedEffect(dreamActive) {
        if (!dreamActive) {
            fadedIn = false
            return@LaunchedEffect
        }
        timedOut = false
        fadedIn = true
        delay(DREAM_MAX_ACTIVE_MS)
        timedOut = true
    }

    // Very slow burn-in drift, strictly capped to +/-24dp inside the center area.
    LaunchedEffect(isActive) {
        if (!isActive) return@LaunchedEffect
        val rng = Random(System.nanoTime())
        while (true) {
            delay(DREAM_DRIFT_INTERVAL_MS)
            driftTargetDp = Offset(
                x = rng.nextInt(-DREAM_DRIFT_MAX_DP, DREAM_DRIFT_MAX_DP + 1).toFloat(),
                y = rng.nextInt(-DREAM_DRIFT_MAX_DP, DREAM_DRIFT_MAX_DP + 1).toFloat(),
            )
        }
    }

    val masterAlpha by animateFloatAsState(
        targetValue = if (fadedIn && isActive) 1f else 0f,
        animationSpec = tween(durationMillis = DREAM_FADE_IN_MS, easing = LinearEasing),
        label = "dreamMasterAlpha"
    )
    val driftOffsetDp by animateOffsetAsState(
        targetValue = driftTargetDp,
        animationSpec = tween(durationMillis = DREAM_DRIFT_TRANSITION_MS, easing = LinearEasing),
        label = "dreamDrift"
    )

    val bassEnergy = if (beatMonitor != null && beatMonitor.usingRealAudio && beatMonitor.levels.size >= 2) {
        beatMonitor.levels[0] * 0.55f + beatMonitor.levels[1] * 0.45f
    } else {
        0f
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF000000)),
        contentAlignment = Alignment.Center
    ) {
        // After 30 minutes or dream stop, render pure black and run zero loops.
        if (!isActive && masterAlpha < 0.01f) {
            return@Box
        }

        Column(
            modifier = Modifier
                .offset(x = driftOffsetDp.x.dp, y = driftOffsetDp.y.dp)
                .alpha(masterAlpha)
                .width(240.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Box(
                modifier = Modifier
                    .width(240.dp)
                    .height(116.dp),
                contentAlignment = Alignment.Center,
            ) {
                DreamPixelCat(
                    active = isActive,
                    dimMode = true,
                    catStyle = catStyle,
                    forcedScene = null,
                    isMusicPlaying = isMusicPlaying,
                    isMusicPaused = isMusicPaused,
                    bassEnergy = bassEnergy,
                    hasRealAudio = beatMonitor?.usingRealAudio == true && allowVisualizer,
                    width = 240.dp,
                )
            }

            AnimatedVisibility(
                visible = media != null && isActive,
                enter = fadeIn(tween(800)),
                exit = fadeOut(tween(800)),
            ) {
                if (media != null) {
                    DreamMediaControls(media = media, active = isActive)
                }
            }
        }
    }
}

@Composable
private fun DreamMediaControls(
    media: MediaPlaybackInfo,
    active: Boolean,
) {
    var positionMs by remember(media.trackId, media.positionMs, media.lastPositionUpdateElapsedMs) {
        mutableLongStateOf(estimateDreamPos(media))
    }

    // 1Hz progress update strictly while dreaming + active + playing.
    LaunchedEffect(media.trackId, media.isPlaying, active, media.positionMs, media.lastPositionUpdateElapsedMs) {
        positionMs = estimateDreamPos(media)
        if (!active || !media.isPlaying) return@LaunchedEffect
        while (true) {
            delay(1_000L)
            positionMs = estimateDreamPos(media)
        }
    }

    val dimText = Color(0xFF6E6E75)
    val dimSub = Color(0xFF4A4A50)
    val duration = media.durationMs.coerceAtLeast(1L)
    val progress = (positionMs.toFloat() / duration.toFloat()).coerceIn(0f, 1f)

    Column(
        modifier = Modifier
            .padding(top = 28.dp)
            .width(240.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val art = remember(media.trackId, media.albumArt) { media.albumArt?.asImageBitmap() }
            if (art != null) {
                Image(
                    bitmap = art,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .alpha(0.40f)
                )
                Spacer(modifier = Modifier.width(12.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = media.title,
                    color = dimText,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (media.artist.isNotBlank()) {
                    Text(
                        text = media.artist,
                        color = dimSub,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(2.dp)
                .clip(RoundedCornerShape(1.dp))
                .background(Color(0xFF1F1F22))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(progress)
                    .height(2.dp)
                    .background(Color(0xFF5A5A62))
            )
        }

        Spacer(modifier = Modifier.height(14.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            DreamControlButton(onClick = media.onPrevious) {
                Canvas(modifier = Modifier.size(14.dp)) {
                    val w = size.width
                    val h = size.height
                    drawRect(dimText, Offset(0f, h * 0.1f), Size(w * 0.18f, h * 0.8f))
                    val p = Path().apply {
                        moveTo(w * 0.95f, h * 0.1f)
                        lineTo(w * 0.25f, h * 0.5f)
                        lineTo(w * 0.95f, h * 0.9f)
                        close()
                    }
                    drawPath(p, dimText)
                }
            }
            DreamControlButton(onClick = media.onPlayPause) {
                Canvas(modifier = Modifier.size(16.dp)) {
                    val w = size.width
                    val h = size.height
                    if (media.isPlaying) {
                        val corner = CornerRadius(w * 0.08f, w * 0.08f)
                        drawRoundRect(dimText, Offset(w * 0.18f, h * 0.12f), Size(w * 0.24f, h * 0.76f), corner)
                        drawRoundRect(dimText, Offset(w * 0.58f, h * 0.12f), Size(w * 0.24f, h * 0.76f), corner)
                    } else {
                        val p = Path().apply {
                            moveTo(w * 0.22f, h * 0.1f)
                            lineTo(w * 0.88f, h * 0.5f)
                            lineTo(w * 0.22f, h * 0.9f)
                            close()
                        }
                        drawPath(p, dimText)
                    }
                }
            }
            DreamControlButton(onClick = media.onNext) {
                Canvas(modifier = Modifier.size(14.dp)) {
                    val w = size.width
                    val h = size.height
                    val p = Path().apply {
                        moveTo(w * 0.05f, h * 0.1f)
                        lineTo(w * 0.75f, h * 0.5f)
                        lineTo(w * 0.05f, h * 0.9f)
                        close()
                    }
                    drawPath(p, dimText)
                    drawRect(dimText, Offset(w * 0.82f, h * 0.1f), Size(w * 0.18f, h * 0.8f))
                }
            }
        }
    }
}

@Composable
private fun DreamControlButton(
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

private fun estimateDreamPos(media: MediaPlaybackInfo): Long {
    if (!media.isPlaying || media.lastPositionUpdateElapsedMs <= 0L) {
        return media.positionMs.coerceIn(0L, media.durationMs.coerceAtLeast(media.positionMs))
    }
    val delta = (SystemClock.elapsedRealtime() - media.lastPositionUpdateElapsedMs).coerceAtLeast(0L)
    val est = media.positionMs + (delta * media.playbackSpeed).toLong()
    return if (media.durationMs > 0L) est.coerceIn(0L, media.durationMs) else est.coerceAtLeast(0L)
}
