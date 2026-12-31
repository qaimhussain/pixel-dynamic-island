package com.example.dynamicisland

import android.util.Log
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sin
import kotlin.random.Random

private const val SPRITE_W = 16
private const val SPRITE_H = 12
private const val BALL_PX = 3

/**
 * Global toggle holder for the Pixel cat feature.
 * Default OFF: when false, no composable drawing, timers, or animations run.
 */
object PixelCatController {
    private const val TAG = "PixelCat"

    var enabled by mutableStateOf(false)
        private set

    var catStyle by mutableStateOf(CatStyle.MALE)
        private set

    private var lastDecisionLog: String? = null

    fun applyEnabled(value: Boolean) {
        if (enabled != value) {
            Log.d(TAG, "TOGGLE enabled=$value style=${catStyle.name}")
        }
        enabled = value
    }

    fun applyStyle(style: CatStyle) {
        if (catStyle != style) {
            Log.d(TAG, "STYLE style=${style.name} enabled=$enabled")
        }
        catStyle = style
    }

    fun logVisibility(visible: Boolean, reason: String, details: String) {
        val line = "${if (visible) "SHOW" else "HIDE"} reason=$reason $details"
        if (line != lastDecisionLog) {
            lastDecisionLog = line
            Log.d(TAG, line)
        }
    }
}

private enum class CatAction {
    BAT,
    CHASE,
    POUNCE,
    ROLL_OVER,
    SIT_WATCH,
    SLEEP,
}

private val STAND_FRAMES: Array<Array<String>> = arrayOf(
    arrayOf(
        "................",
        "........W...W...",
        "........WWWWW...",
        "..W....WWWWWWW..",
        ".W.....WEWWEWW..",
        ".WW....WWWWWWW..",
        "..WWWWWWWWWW....",
        "...WWWWWWWWW....",
        "...WWWWWWWWW....",
        "...WW..WW.WW....",
        "...WW..WW.WW....",
        "................",
    ),
    arrayOf(
        "................",
        "................",
        ".W......W...W...",
        ".W......WWWWW...",
        ".W.....WWWWWWW..",
        ".WW....WEWWEWW..",
        "..WWWWWWWWWWW...",
        "...WWWWWWWWW....",
        "...WWWWWWWWW....",
        "...WW..WW.WW....",
        "...WW..WW.WW....",
        "................",
    ),
    arrayOf(
        "................",
        "W.......W...W...",
        ".W......WWWWW...",
        ".W.....WWWWWWW..",
        ".W.....WEWWEWW..",
        "..W....WWWWWWW..",
        "..WWWWWWWWWW....",
        "...WWWWWWWWW....",
        "...WWWWWWWWW....",
        "...WW..WW.WW....",
        "...WW..WW.WW....",
        "................",
    ),
)

private val POUNCE_FRAME: Array<String> = arrayOf(
    "................",
    "................",
    ".W..............",
    ".W..............",
    "..WW............",
    "..WWW...W...W...",
    "...WWWWWWWWWW...",
    "...WWWWWWWWWWW..",
    "...WWWWWEWWEWW..",
    "...WW...WWWWWW..",
    "...WW....WW.WW..",
    "................",
)

private val ROLL_FRAMES: Array<Array<String>> = arrayOf(
    arrayOf(
        "................",
        "................",
        "................",
        "....WWWWWWWW....",
        "...WWWEWWEWWW...",
        "...WWWWWWWWWW...",
        "...WWWWWWWWWW...",
        "...WW..WW..WW...",
        "....W..WW..W....",
        "................",
        "................",
        "................",
    ),
    arrayOf(
        "................",
        "................",
        "....W..WW..W....",
        "...WW..WW..WW...",
        "...WWWWWWWWWW...",
        "...WWWWWWWWWW...",
        "...WWWEWWEWWW...",
        "....WWWWWWWW....",
        "................",
        "................",
        "................",
        "................",
    ),
)

private val SLEEP_FRAMES: Array<Array<String>> = arrayOf(
    arrayOf(
        "................",
        "................",
        "................",
        "................",
        "................",
        "........W...W...",
        "....WWWWWWWWW...",
        "...WWWWWWWWWWW..",
        "..WWWWWEWWEWWW..",
        "..WWWWWWWWWWW...",
        "..WWWWWWWWWWW...",
        "................",
    ),
    arrayOf(
        "................",
        "................",
        "................",
        "................",
        "................",
        "....WWW.W...W...",
        "...WWWWWWWWWW...",
        "..WWWWWWWWWWWW..",
        "..WWWWWEWWEWWW..",
        "..WWWWWWWWWWW...",
        "..WWWWWWWWWWW...",
        "................",
    ),
)

@Stable
private class CatSceneState {
    var action by mutableStateOf(CatAction.SIT_WATCH)
    var frameIndex by mutableIntStateOf(0)
    // Normalized horizontal positions (0f = left edge, 1f = right edge of cat stage).
    var catX by mutableFloatStateOf(0.28f)
    var catTargetX by mutableFloatStateOf(0.28f)
    var catJumpY by mutableFloatStateOf(0f) // 0f = ground, 1f = jump peak
    var ballX by mutableFloatStateOf(0.76f)
    var ballVelX by mutableFloatStateOf(0f)
    var facingLeft by mutableStateOf(false)
    var actionTimeMs by mutableFloatStateOf(0f)
}

/**
 * Minimal pixel cat with a tiny 3px ball rendered strictly inside Canvas draw phase
 * (zero recomposition of the surrounding island).
 *
 * - Music playing: randomly bats, chases, pounces, sits & watches, and rolls over on beat-like timing.
 * - Music paused: curls up and sleeps beside the ball.
 * - Dim mode: soft grey palette capped at <=30 fps.
 */
@Composable
fun PixelCatSprite(
    isPlaying: Boolean,
    isScreenOn: Boolean,
    isHidden: Boolean,
    dimMode: Boolean = false,
    width: Dp = 32.dp,
    height: Dp = 15.dp,
    maxFps: Int = 30,
) {
    // Keep cat visible whenever allowed by toggle/state; gate animation strictly on screen+unlock.
    val visible = !isHidden && PixelCatController.enabled
    val canAnimate = visible && isScreenOn
    val scene = remember { CatSceneState() }

    val bodyColor = if (dimMode) Color(0xFF4F4F56) else Color(0xFFEAEAEF)
    val eyeColor = if (dimMode) Color(0xFF0A0A0C) else Color(0xFF141416)
    val ballColor = if (dimMode) Color(0xFF3E3E45) else Color(0xFFA8A8B2)
    val bowPinkColor = if (dimMode) Color(0xFF9E5A72) else Color(0xFFF28FB0)
    val bowKnotColor = if (dimMode) Color(0xFF7A4056) else Color(0xFFC86486)
    val catStyle = PixelCatController.catStyle
    val isFemale = catStyle == CatStyle.FEMALE

    LaunchedEffect(visible, canAnimate, isPlaying, isHidden, catStyle) {
        val reason = when {
            !PixelCatController.enabled -> "toggle_off"
            isHidden -> "island_hidden"
            !canAnimate -> "show_static_locked_or_screen_off"
            isPlaying -> "show_playing"
            else -> "show_paused_sleeping"
        }
        PixelCatController.logVisibility(
            visible = visible,
            reason = reason,
            details = "toggle=${PixelCatController.enabled} style=${catStyle.name} " +
                "media=${if (isPlaying) "playing" else "paused"} screenActive=$isScreenOn " +
                "isHidden=$isHidden",
        )
    }

    val visibilitySpring = spring<Float>(
        dampingRatio = 0.8f,
        stiffness = Spring.StiffnessMediumLow
    )
    val alphaState = animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = visibilitySpring,
        label = "pixelCatAlpha"
    )
    val scaleState = animateFloatAsState(
        targetValue = if (visible) 1f else 0.72f,
        animationSpec = visibilitySpring,
        label = "pixelCatScale"
    )

    val shouldPlay = isPlaying && canAnimate

    // Action picker (stops completely when locked, screen off, or hidden).
    LaunchedEffect(shouldPlay, canAnimate) {
        if (!canAnimate) {
            scene.action = CatAction.SLEEP
            scene.frameIndex = 0
            scene.catJumpY = 0f
            scene.ballVelX = 0f
            return@LaunchedEffect
        }
        if (!shouldPlay) {
            scene.action = CatAction.SLEEP
            scene.frameIndex = 0
            scene.catJumpY = 0f
            scene.ballVelX = 0f
            return@LaunchedEffect
        }

        val rng = Random(System.nanoTime())
        var beatCounter = 0
        while (true) {
            beatCounter++
            val nextAction = when {
                isPlaying && beatCounter % 3 == 0 -> CatAction.ROLL_OVER
                else -> when (rng.nextInt(5)) {
                    0 -> CatAction.BAT
                    1 -> CatAction.CHASE
                    2 -> CatAction.POUNCE
                    3 -> CatAction.ROLL_OVER
                    else -> CatAction.SIT_WATCH
                }
            }
            scene.action = nextAction
            scene.actionTimeMs = 0f
            scene.frameIndex = 0

            val durationMs = when (nextAction) {
                CatAction.BAT -> {
                    // Push ball toward the opposite side cleanly.
                    val pushDir = if (scene.ballX > 0.5f) -1f else 1f
                    scene.ballVelX = pushDir * 0.42f
                    scene.facingLeft = pushDir < 0f
                    1_200L
                }
                CatAction.CHASE -> {
                    scene.catTargetX = scene.ballX.coerceIn(0.18f, 0.82f)
                    scene.facingLeft = scene.catTargetX < scene.catX
                    1_600L
                }
                CatAction.POUNCE -> {
                    scene.catTargetX = scene.ballX.coerceIn(0.20f, 0.80f)
                    scene.facingLeft = scene.catTargetX < scene.catX
                    950L
                }
                CatAction.ROLL_OVER -> 1_100L
                CatAction.SIT_WATCH -> 1_800L
                CatAction.SLEEP -> 1_000L
            }
            delay(durationMs)
        }
    }

    // Smooth physics & frame ticker (strictly off when locked, screen off, or hidden).
    LaunchedEffect(shouldPlay, canAnimate, maxFps) {
        if (!canAnimate) return@LaunchedEffect
        val frameDelayMs = if (shouldPlay) {
            (1000L / maxFps.coerceIn(8, 30))
        } else {
            1_000L // 1 fps gentle breathing when asleep
        }
        val dtSec = frameDelayMs / 1000f
        var elapsed = 0f

        while (true) {
            delay(frameDelayMs)
            elapsed += dtSec
            scene.actionTimeMs += frameDelayMs

            if (!shouldPlay) {
                scene.frameIndex = (scene.frameIndex + 1) % SLEEP_FRAMES.size
                scene.catJumpY = 0f
                scene.ballVelX = 0f
                continue
            }

            // Smoothly update rolling 3px ball with gentle friction & wall bounce.
            if (abs(scene.ballVelX) > 0.004f) {
                var nextBall = scene.ballX + scene.ballVelX * dtSec
                if (nextBall < 0.08f) {
                    nextBall = 0.08f
                    scene.ballVelX = abs(scene.ballVelX) * 0.72f
                } else if (nextBall > 0.92f) {
                    nextBall = 0.92f
                    scene.ballVelX = -abs(scene.ballVelX) * 0.72f
                }
                scene.ballX = nextBall
                scene.ballVelX *= 0.96f
            } else {
                scene.ballVelX = 0f
            }

            // Smoothly ease cat toward targetX (no jitter).
            val dx = scene.catTargetX - scene.catX
            if (abs(dx) > 0.005f) {
                scene.catX += dx * (dtSec * 3.8f).coerceAtMost(0.45f)
            }

            when (scene.action) {
                CatAction.POUNCE -> {
                    val t = (scene.actionTimeMs / 950f).coerceIn(0f, 1f)
                    scene.catJumpY = sin(t * Math.PI).toFloat()
                    scene.frameIndex = 0
                }
                CatAction.ROLL_OVER -> {
                    scene.catJumpY = 0f
                    scene.frameIndex = ((scene.actionTimeMs / 260f).toInt()) % ROLL_FRAMES.size
                }
                CatAction.BAT, CatAction.CHASE, CatAction.SIT_WATCH -> {
                    scene.catJumpY = 0f
                    scene.frameIndex = ((elapsed * 5f).toInt()) % STAND_FRAMES.size
                }
                CatAction.SLEEP -> {
                    scene.catJumpY = 0f
                    scene.frameIndex = 0
                }
            }
        }
    }

    Canvas(
        modifier = Modifier
            .size(width = width, height = height)
            .graphicsLayer {
                alpha = alphaState.value
                val s = scaleState.value
                scaleX = s
                scaleY = s
            }
    ) {
        val grid = when (scene.action) {
            CatAction.SLEEP -> SLEEP_FRAMES[scene.frameIndex.coerceIn(0, SLEEP_FRAMES.lastIndex)]
            CatAction.POUNCE -> POUNCE_FRAME
            CatAction.ROLL_OVER -> ROLL_FRAMES[scene.frameIndex.coerceIn(0, ROLL_FRAMES.lastIndex)]
            CatAction.BAT, CatAction.CHASE, CatAction.SIT_WATCH ->
                STAND_FRAMES[scene.frameIndex.coerceIn(0, STAND_FRAMES.lastIndex)]
        }

        // Fit strictly inside BOTH width and height with vertical headroom so jumps never clip outside pill bounds.
        val pixelSize = minOf(size.height / SPRITE_H, size.width / SPRITE_W).coerceAtLeast(1f)
        val catDrawW = pixelSize * SPRITE_W
        val catDrawH = pixelSize * SPRITE_H
        val maxCatStartX = (size.width - catDrawW).coerceAtLeast(0f)
        val catStartX = floor(maxCatStartX * scene.catX.coerceIn(0f, 1f))
        val availableHeadroom = (size.height - catDrawH).coerceAtLeast(0f)
        val maxJumpPx = maxOf(availableHeadroom, pixelSize * 1.0f)
        val jumpLiftPx = floor(scene.catJumpY * maxJumpPx).coerceIn(0f, availableHeadroom.coerceAtLeast(0f))
        val catStartY = floor((size.height - catDrawH) - jumpLiftPx).coerceAtLeast(0f)
        val rectSize = Size(pixelSize + 0.5f, pixelSize + 0.5f)

        // Draw crisp pixel cat silhouette + 2 dark eyes (no outlines, no background).
        val flip = scene.facingLeft
        for (r in 0 until SPRITE_H) {
            val row = grid[r]
            val y = catStartY + r * pixelSize
            for (c in 0 until SPRITE_W) {
                val drawCol = if (flip) (SPRITE_W - 1 - c) else c
                when (row[c]) {
                    'W' -> drawRect(
                        color = bodyColor,
                        topLeft = Offset(catStartX + drawCol * pixelSize, y),
                        size = rectSize,
                    )
                    'E' -> drawRect(
                        color = eyeColor,
                        topLeft = Offset(catStartX + drawCol * pixelSize, y),
                        size = rectSize,
                    )
                }
            }
        }

        // Pink pixel collar strap around the neck when Female style is selected (follows every pose).
        if (isFemale) {
            val (neckCol, neckRow) = when (scene.action) {
                CatAction.SLEEP -> 9 to 8
                CatAction.POUNCE -> 10 to 9
                CatAction.ROLL_OVER -> 8 to 7
                CatAction.BAT, CatAction.CHASE, CatAction.SIT_WATCH -> 9 to 6
            }
            for (offset in -2..2) {
                val c = neckCol + offset
                if (c !in 0 until SPRITE_W || neckRow !in 0 until SPRITE_H) continue
                if (grid[neckRow][c] != 'W') continue
                val drawCol = if (flip) (SPRITE_W - 1 - c) else c
                drawRect(
                    color = if (offset == 0) bowKnotColor else bowPinkColor,
                    topLeft = Offset(catStartX + drawCol * pixelSize, catStartY + neckRow * pixelSize),
                    size = rectSize,
                )
            }
        }

        // Draw tiny 3x3px ball resting on the same baseline (row 10).
        val ballSizePx = pixelSize * (BALL_PX * 0.65f)
        val ballCenterX = (size.width * scene.ballX.coerceIn(0.06f, 0.94f))
        val ballTopY = size.height - pixelSize - ballSizePx
        drawRect(
            color = ballColor,
            topLeft = Offset(floor(ballCenterX - ballSizePx / 2f), floor(ballTopY)),
            size = Size(ballSizePx, ballSizePx),
        )
    }
}
