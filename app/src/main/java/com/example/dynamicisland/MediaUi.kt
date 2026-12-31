package com.example.dynamicisland

import android.graphics.Bitmap
import android.os.SystemClock
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.sin

/**
 * Draw-phase state holder for playback position and wave phase.
 * Reading these values inside Canvas / graphicsLayer avoids recomposing ExpandedMediaContent.
 */
@Stable
private class SeekPlaybackState(initialPosMs: Long) {
    var positionMs by mutableLongStateOf(initialPosMs)
    var wavePhase by mutableFloatStateOf(0f)
    var isDragging by mutableStateOf(false)
    var dragPositionMs by mutableLongStateOf(initialPosMs)
    var pendingSeekMs by mutableStateOf<Long?>(null)
    var pendingSeekSentAtElapsedMs by mutableLongStateOf(0L)
}

@Composable
fun CompactMediaContent(
    media: MediaPlaybackInfo,
    idleHeight: Dp,
    isScreenOn: Boolean,
    isHidden: Boolean,
) {
    val eqColor = Color(media.accentColorArgb)
    val shouldAnimateEq = isScreenOn && media.isPlaying && !isHidden
    val artSize = (idleHeight - 6.dp).coerceIn(14.dp, 28.dp)
    val eqHeight = (idleHeight - 10.dp).coerceIn(10.dp, 18.dp)
    val eqWidth = (eqHeight * 1.2f).coerceIn(12.dp, 22.dp)
    val showCat = PixelCatController.enabled

    Row(
        modifier = Modifier
            .fillMaxSize()
            // Extra right padding keeps the pixel cat safely inside the pill's rounded end curve.
            .padding(start = 6.dp, end = if (showCat) 10.dp else 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        AlbumArtThumbnail(
            trackId = media.trackId,
            bitmap = media.albumArt,
            size = artSize,
            shape = CircleShape,
        )
        if (showCat) {
            PixelCatSprite(
                isPlaying = media.isPlaying,
                isScreenOn = isScreenOn,
                isHidden = isHidden,
                width = 30.dp,
                height = (idleHeight - 8.dp).coerceIn(12.dp, 20.dp),
            )
        } else {
            EqualizerBars(
                color = eqColor,
                isAnimating = shouldAnimateEq,
                realLevelsProvider = null,
                width = eqWidth,
                height = eqHeight,
            )
        }
    }
}

@Composable
fun ExpandedMediaContent(
    media: MediaPlaybackInfo,
    isExpanded: Boolean,
    isScreenOn: Boolean,
    onInteraction: () -> Unit,
    onScrubbingChange: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val beatMonitor = remember { AudioBeatMonitor(context) }

    val visualizerActive = isExpanded && isScreenOn && media.isPlaying
    LaunchedEffect(visualizerActive) {
        beatMonitor.setActive(visualizerActive)
    }
    DisposableEffect(Unit) {
        onDispose { beatMonitor.release() }
    }

    val seekState = remember(media.trackId) {
        SeekPlaybackState(computeEstimatedPositionMs(media))
    }

    // Release pending seek hold once PlaybackState confirms a newer position update.
    LaunchedEffect(media.lastPositionUpdateElapsedMs, media.positionMs) {
        val pending = seekState.pendingSeekMs
        if (pending != null && !seekState.isDragging) {
            val nowElapsed = SystemClock.elapsedRealtime()
            val confirmedByCallback = media.lastPositionUpdateElapsedMs > seekState.pendingSeekSentAtElapsedMs
            val timedOut = (nowElapsed - seekState.pendingSeekSentAtElapsedMs) > 2_500L
            if (confirmedByCallback || timedOut) {
                seekState.pendingSeekMs = null
                seekState.positionMs = computeEstimatedPositionMs(media)
            }
        } else if (!seekState.isDragging) {
            seekState.positionMs = computeEstimatedPositionMs(media)
        }
    }

    // Frame-synced clock updates ONLY draw-phase state (zero full-player recomposition).
    LaunchedEffect(
        isExpanded,
        isScreenOn,
        media.isPlaying,
        media.trackId,
        media.positionMs,
        media.lastPositionUpdateElapsedMs,
        media.playbackSpeed,
        media.durationMs,
    ) {
        if (!isExpanded || !isScreenOn || !media.isPlaying) {
            if (!seekState.isDragging && seekState.pendingSeekMs == null) {
                seekState.positionMs = computeEstimatedPositionMs(media)
            }
            return@LaunchedEffect
        }
        var lastFrameNanos = 0L
        while (true) {
            withFrameNanos { frameNanos ->
                if (lastFrameNanos != 0L) {
                    val dtSec = ((frameNanos - lastFrameNanos) / 1_000_000_000f).coerceIn(0f, 0.1f)
                    seekState.wavePhase = (seekState.wavePhase + dtSec * 4.5f) % (2f * PI.toFloat())
                }
                lastFrameNanos = frameNanos
                if (!seekState.isDragging && seekState.pendingSeekMs == null) {
                    seekState.positionMs = computeEstimatedPositionMs(media)
                }
            }
        }
    }

    val accent = Color(media.accentColorArgb)
    val secondary = Color(media.secondaryColorArgb)
    val gradient = remember(media.trackId, media.accentColorArgb, media.secondaryColorArgb) {
        Brush.linearGradient(
            colors = listOf(
                accent.copy(alpha = 0.28f),
                secondary.copy(alpha = 0.22f),
                Color.Black,
            )
        )
    }

    val duration = media.durationMs.coerceAtLeast(1L)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(gradient)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        // Top row: large rounded album art + title/artist + 4 real-beat bars
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AlbumArtThumbnail(
                trackId = media.trackId,
                bitmap = media.albumArt,
                size = 58.dp,
                shape = RoundedCornerShape(14.dp),
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = media.title,
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (media.artist.isNotBlank()) {
                    Text(
                        text = media.artist,
                        color = Color(0xFFD0D0D5),
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Spacer(modifier = Modifier.width(8.dp))
            EqualizerBars(
                color = accent,
                isAnimating = visualizerActive,
                realLevelsProvider = {
                    if (beatMonitor.usingRealAudio) beatMonitor.levels else null
                },
                width = 22.dp,
                height = 20.dp,
            )
        }

        // Middle: draw-phase wavy seek bar + 1Hz-only elapsed time label
        Column(modifier = Modifier.fillMaxWidth()) {
            WavySeekBar(
                seekState = seekState,
                durationMs = duration,
                accent = accent,
                isPlaying = media.isPlaying && isScreenOn,
                enabled = media.canSeek && media.durationMs > 0L,
                onSeekStart = { fraction ->
                    seekState.isDragging = true
                    seekState.dragPositionMs = (fraction * duration).toLong()
                    onScrubbingChange(true)
                },
                onSeekChange = { fraction ->
                    seekState.dragPositionMs = (fraction * duration).toLong()
                },
                onSeekEnd = {
                    val target = seekState.dragPositionMs.coerceIn(0L, duration)
                    seekState.isDragging = false
                    seekState.pendingSeekMs = target
                    seekState.pendingSeekSentAtElapsedMs = SystemClock.elapsedRealtime()
                    seekState.positionMs = target
                    media.onSeekTo(target)
                    onScrubbingChange(false)
                }
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                ElapsedTimeLabel(seekState = seekState)
                Text(
                    text = if (media.durationMs > 0L) formatTimeMs(media.durationMs) else "--:--",
                    color = Color(0xFFB5B5BA),
                    fontSize = 10.sp
                )
            }
        }

        // Bottom: tactile buttons that shrink on press + smooth play/pause icon morph
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            PreviousIconButton(
                onClick = {
                    onInteraction()
                    media.onPrevious()
                }
            )
            PlayPauseMorphButton(
                isPlaying = media.isPlaying,
                onClick = {
                    onInteraction()
                    media.onPlayPause()
                }
            )
            NextIconButton(
                onClick = {
                    onInteraction()
                    media.onNext()
                }
            )
        }
    }
}

@Composable
private fun ElapsedTimeLabel(seekState: SeekPlaybackState) {
    // Recompose ONLY when the whole second changes (1Hz max), never on every 120Hz frame.
    val wholeSecond by remember(seekState) {
        derivedStateOf {
            val ms = when {
                seekState.isDragging -> seekState.dragPositionMs
                seekState.pendingSeekMs != null -> seekState.pendingSeekMs!!
                else -> seekState.positionMs
            }
            (ms / 1000L).coerceAtLeast(0L)
        }
    }
    Text(
        text = formatTimeMs(wholeSecond * 1000L),
        color = Color(0xFFB5B5BA),
        fontSize = 10.sp
    )
}

@Composable
private fun WavySeekBar(
    seekState: SeekPlaybackState,
    durationMs: Long,
    accent: Color,
    isPlaying: Boolean,
    enabled: Boolean,
    onSeekStart: (Float) -> Unit,
    onSeekChange: (Float) -> Unit,
    onSeekEnd: () -> Unit,
) {
    var widthPx by remember { mutableIntStateOf(1) }

    val waveAmpState = animateFloatAsState(
        targetValue = if (isPlaying) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow),
        label = "waveAmp"
    )
    val thumbRadiusState = animateDpAsState(
        targetValue = if (seekState.isDragging) 9.dp else 6.dp,
        animationSpec = spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessMedium),
        label = "thumbRadius"
    )

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(28.dp)
            .onSizeChanged { widthPx = it.width }
            // Consume ALL down/horizontal/vertical drag events on the seek bar so they
            // never leak out to collapse or swipe handlers.
            .pointerInput(enabled, durationMs) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    if (!enabled) {
                        // Still swallow gestures so a disabled bar doesn't collapse the island.
                        while (true) {
                            val event = awaitPointerEvent()
                            event.changes.forEach { it.consume() }
                            if (event.changes.none { it.pressed }) break
                        }
                        return@awaitEachGesture
                    }

                    val padPx = 9.dp.toPx()
                    val usable = (widthPx - padPx * 2f).coerceAtLeast(1f)
                    fun xToFraction(x: Float): Float = ((x - padPx) / usable).coerceIn(0f, 1f)

                    onSeekStart(xToFraction(down.position.x))
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id }
                            ?: event.changes.firstOrNull()
                        if (change == null || !change.pressed) {
                            change?.consume()
                            onSeekEnd()
                            break
                        }
                        change.consume()
                        onSeekChange(xToFraction(change.position.x))
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        // Read positionMs, wavePhase, waveAmpState, and thumbRadiusState strictly inside Canvas draw phase.
        Canvas(modifier = Modifier.fillMaxSize()) {
            val activeMs = when {
                seekState.isDragging -> seekState.dragPositionMs
                seekState.pendingSeekMs != null -> seekState.pendingSeekMs!!
                else -> seekState.positionMs
            }
            val progress = (activeMs.toFloat() / durationMs.coerceAtLeast(1L).toFloat()).coerceIn(0f, 1f)

            val cy = size.height / 2f
            val pad = 9.dp.toPx()
            val trackStart = pad
            val trackEnd = (size.width - pad).coerceAtLeast(trackStart + 1f)
            val trackWidth = trackEnd - trackStart
            val thumbX = trackStart + trackWidth * progress
            val strokePx = 3.dp.toPx()

            drawLine(
                color = Color.White.copy(alpha = 0.22f),
                start = Offset(thumbX, cy),
                end = Offset(trackEnd, cy),
                strokeWidth = strokePx,
                cap = StrokeCap.Round
            )

            val ampPx = 3.2.dp.toPx() * waveAmpState.value
            val phase = seekState.wavePhase
            val activeLen = (thumbX - trackStart).coerceAtLeast(0f)
            if (activeLen > 1f) {
                if (ampPx < 0.15f) {
                    drawLine(
                        color = accent,
                        start = Offset(trackStart, cy),
                        end = Offset(thumbX, cy),
                        strokeWidth = strokePx,
                        cap = StrokeCap.Round
                    )
                } else {
                    val path = Path()
                    val step = 4.dp.toPx()
                    val wavelength = 28.dp.toPx()
                    var x = trackStart
                    path.moveTo(x, cy + sin((x / wavelength) * 2f * PI.toFloat() - phase) * ampPx)
                    while (x < thumbX) {
                        x = (x + step).coerceAtMost(thumbX)
                        val y = cy + sin((x / wavelength) * 2f * PI.toFloat() - phase) * ampPx
                        path.lineTo(x, y)
                    }
                    drawPath(
                        path = path,
                        color = accent,
                        style = Stroke(width = strokePx, cap = StrokeCap.Round)
                    )
                }
            }

            drawCircle(
                color = if (enabled) Color.White else Color.White.copy(alpha = 0.5f),
                radius = thumbRadiusState.value.toPx(),
                center = Offset(thumbX, cy)
            )
        }
    }
}

@Composable
private fun EqualizerBars(
    color: Color,
    isAnimating: Boolean,
    realLevelsProvider: (() -> FloatArray?)?,
    width: Dp,
    height: Dp,
) {
    val barWidth = width / 7f
    val dotScale = (barWidth.value / height.value).coerceIn(0.18f, 0.35f)

    // Smooth one-shot spring between active bars and 4 resting dots (no loop when paused).
    val activityScaleState = animateFloatAsState(
        targetValue = if (isAnimating) 1f else 0f,
        animationSpec = spring(
            dampingRatio = 0.8f,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "eqActivityScale"
    )

    if (isAnimating) {
        // Fallback transition is used dynamically inside graphicsLayer only when real FFT is null.
        val transition = rememberInfiniteTransition(label = "eqBarsFallback")
        val f0 = transition.animateFloat(
            0.25f, 0.95f,
            infiniteRepeatable(tween(420, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "f0"
        )
        val f1 = transition.animateFloat(
            0.85f, 0.22f,
            infiniteRepeatable(tween(360, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "f1"
        )
        val f2 = transition.animateFloat(
            0.30f, 1.0f,
            infiniteRepeatable(tween(500, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "f2"
        )
        val f3 = transition.animateFloat(
            0.70f, 0.20f,
            infiniteRepeatable(tween(390, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "f3"
        )
        val fallbacks = arrayOf(f0, f1, f2, f3)

        Row(
            modifier = Modifier.size(width = width, height = height),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            for (i in 0 until 4) {
                val fb = fallbacks[i]
                Box(
                    modifier = Modifier
                        .width(barWidth)
                        .height(height)
                        // Strictly layer/draw-phase read — zero recomposition per frame.
                        .graphicsLayer {
                            val t = activityScaleState.value
                            val real = realLevelsProvider?.invoke()
                            val raw = if (real != null) real.getOrElse(i) { dotScale } else fb.value
                            scaleY = dotScale + (raw - dotScale) * t
                        }
                        .clip(CircleShape)
                        .background(color)
                )
            }
        }
    } else {
        val resting = floatArrayOf(0.55f, 0.75f, 0.65f, 0.45f)
        Row(
            modifier = Modifier.size(width = width, height = height),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            for (i in resting.indices) {
                val rest = resting[i]
                Box(
                    modifier = Modifier
                        .width(barWidth)
                        .height(height)
                        .graphicsLayer {
                            val t = activityScaleState.value
                            scaleY = dotScale + (rest - dotScale) * t
                        }
                        .clip(CircleShape)
                        .background(color)
                )
            }
        }
    }
}

@Composable
internal fun AlbumArtThumbnail(
    trackId: String,
    bitmap: Bitmap?,
    size: Dp,
    shape: RoundedCornerShape,
) {
    // Convert ImageBitmap strictly once per track/bitmap change.
    val imageBitmap = remember(trackId, bitmap) {
        bitmap?.asImageBitmap()
    }
    if (imageBitmap != null) {
        Image(
            bitmap = imageBitmap,
            contentDescription = "Album art",
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(size)
                .clip(shape)
        )
    } else {
        Box(
            modifier = Modifier
                .size(size)
                .clip(shape)
                .background(Color(0xFF2C2C2E)),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .size((size * 0.36f).coerceAtLeast(6.dp))
                    .clip(CircleShape)
                    .background(Color(0xFF34C759))
            )
        }
    }
}

@Composable
private fun PreviousIconButton(onClick: () -> Unit) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.82f else 1f,
        animationSpec = spring(dampingRatio = 0.65f, stiffness = Spring.StiffnessMedium),
        label = "prevScale"
    )

    Box(
        modifier = Modifier
            .size(38.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(CircleShape)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.size(17.dp)) {
            val w = size.width
            val h = size.height
            drawRect(Color.White, Offset(0f, h * 0.1f), Size(w * 0.18f, h * 0.8f))
            val path = Path().apply {
                moveTo(w * 0.95f, h * 0.1f)
                lineTo(w * 0.25f, h * 0.5f)
                lineTo(w * 0.95f, h * 0.9f)
                close()
            }
            drawPath(path, Color.White)
        }
    }
}

@Composable
private fun NextIconButton(onClick: () -> Unit) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.82f else 1f,
        animationSpec = spring(dampingRatio = 0.65f, stiffness = Spring.StiffnessMedium),
        label = "nextScale"
    )

    Box(
        modifier = Modifier
            .size(38.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(CircleShape)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.size(17.dp)) {
            val w = size.width
            val h = size.height
            val path = Path().apply {
                moveTo(w * 0.05f, h * 0.1f)
                lineTo(w * 0.75f, h * 0.5f)
                lineTo(w * 0.05f, h * 0.9f)
                close()
            }
            drawPath(path, Color.White)
            drawRect(Color.White, Offset(w * 0.82f, h * 0.1f), Size(w * 0.18f, h * 0.8f))
        }
    }
}

@Composable
private fun PlayPauseMorphButton(
    isPlaying: Boolean,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.84f else 1f,
        animationSpec = spring(dampingRatio = 0.65f, stiffness = Spring.StiffnessMedium),
        label = "ppScale"
    )
    // 0f = play triangle, 1f = pause double bars
    val morphState = animateFloatAsState(
        targetValue = if (isPlaying) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow),
        label = "ppMorph"
    )

    Box(
        modifier = Modifier
            .size(44.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.18f))
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.size(18.dp)) {
            val morph = morphState.value
            val w = size.width
            val h = size.height
            val left = Path().apply {
                moveTo(lerpF(w * 0.20f, w * 0.16f, morph), lerpF(h * 0.08f, h * 0.12f, morph))
                lineTo(lerpF(w * 0.56f, w * 0.42f, morph), lerpF(h * 0.29f, h * 0.12f, morph))
                lineTo(lerpF(w * 0.56f, w * 0.42f, morph), lerpF(h * 0.71f, h * 0.88f, morph))
                lineTo(lerpF(w * 0.20f, w * 0.16f, morph), lerpF(h * 0.92f, h * 0.88f, morph))
                close()
            }
            val right = Path().apply {
                moveTo(lerpF(w * 0.54f, w * 0.58f, morph), lerpF(h * 0.28f, h * 0.12f, morph))
                lineTo(lerpF(w * 0.90f, w * 0.84f, morph), lerpF(h * 0.50f, h * 0.12f, morph))
                lineTo(lerpF(w * 0.90f, w * 0.84f, morph), lerpF(h * 0.50f, h * 0.88f, morph))
                lineTo(lerpF(w * 0.54f, w * 0.58f, morph), lerpF(h * 0.72f, h * 0.88f, morph))
                close()
            }
            drawPath(left, Color.White)
            drawPath(right, Color.White)
        }
    }
}

private fun lerpF(start: Float, end: Float, fraction: Float): Float =
    start + (end - start) * fraction

private fun computeEstimatedPositionMs(media: MediaPlaybackInfo): Long {
    if (!media.isPlaying || media.lastPositionUpdateElapsedMs <= 0L) {
        return media.positionMs.coerceIn(0L, media.durationMs.coerceAtLeast(media.positionMs))
    }
    val elapsedDelta = (SystemClock.elapsedRealtime() - media.lastPositionUpdateElapsedMs)
        .coerceAtLeast(0L)
    val estimated = media.positionMs + (elapsedDelta * media.playbackSpeed).toLong()
    return if (media.durationMs > 0L) {
        estimated.coerceIn(0L, media.durationMs)
    } else {
        estimated.coerceAtLeast(0L)
    }
}

private fun formatTimeMs(timeMs: Long): String {
    val totalSeconds = (timeMs / 1000L).coerceAtLeast(0L)
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return "%d:%02d".format(minutes, seconds)
}
