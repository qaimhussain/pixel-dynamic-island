package com.example.dynamicisland

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

private const val AUTO_COLLAPSE_DELAY_MS = 4_000L
private const val PAUSED_MEDIA_IDLE_DELAY_MS = 30_000L
private const val PILL_SPRING_DAMPING = 0.8f
private val OLED_BLACK = Color(0xFF000000)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DynamicIslandPill(
    state: IslandState,
    content: IslandContent?,
    isHidden: Boolean,
    isScreenOn: Boolean,
    topOffsetDp: Dp,
    idleWidth: Dp,
    idleHeight: Dp,
    compactWidth: Dp,
    expandedWidth: Dp,
    expandedHeight: Dp,
    onTap: () -> Unit,
    onLongPress: () -> Unit,
    onOutsideTap: () -> Unit,
    onAutoCollapse: () -> Unit,
) {
    var interactionTick by remember { mutableIntStateOf(0) }
    var isScrubbing by remember { mutableStateOf(false) }

    // Single cancellable timer for temporary events (latest token wins, returns to ongoing state).
    val tempToken = IslandStateController.tempToken
    val tempDurationMs = IslandStateController.tempDurationMs
    LaunchedEffect(tempToken, tempDurationMs) {
        if (tempDurationMs > 0L) {
            delay(tempDurationMs)
            IslandStateController.clearTemporary(tempToken)
        }
    }

    // One-shot cancellable timer while expanded (resets on control interaction, pauses while scrubbing).
    LaunchedEffect(state, interactionTick, isScrubbing) {
        if (state == IslandState.EXPANDED && !isScrubbing) {
            delay(AUTO_COLLAPSE_DELAY_MS)
            onAutoCollapse()
        }
    }

    // Collapse paused music from compact to idle after 30s (no polling).
    val isPausedMusicCompact = state == IslandState.COMPACT &&
        content?.media != null &&
        !content.media.isPlaying
    LaunchedEffect(isPausedMusicCompact) {
        if (isPausedMusicCompact) {
            delay(PAUSED_MEDIA_IDLE_DELAY_MS)
            IslandStateController.collapsePausedMediaToIdle()
        }
    }

    // Log every island cat show/hide decision with exact reason.
    val catToggle = PixelCatController.enabled
    val catStyle = PixelCatController.catStyle
    val winner = IslandStateController.activeFeature
    val mediaPlaying = content?.media?.isPlaying
    LaunchedEffect(catToggle, catStyle, state, winner, mediaPlaying, isHidden, isScreenOn) {
        val visible = catToggle &&
            !isHidden &&
            state == IslandState.COMPACT &&
            winner == IslandFeature.MUSIC &&
            content?.media != null
        val reason = when {
            !catToggle -> "toggle_off"
            isHidden -> "island_hidden"
            state == IslandState.IDLE || content == null -> "idle_no_content"
            state == IslandState.EXPANDED -> "expanded"
            winner != IslandFeature.MUSIC -> "higher_priority:$winner"
            content.media == null -> "no_media"
            !isScreenOn -> "show_static_screen_locked"
            mediaPlaying == true -> "show_playing"
            else -> "show_paused"
        }
        PixelCatController.logVisibility(
            visible = visible,
            reason = reason,
            details = "toggle=$catToggle style=${catStyle.name} state=${state.name} " +
                "winner=${winner.name} media=${if (mediaPlaying == null) "none" else if (mediaPlaying) "playing" else "paused"} " +
                "screenActive=$isScreenOn hidden=$isHidden",
        )
    }

    if (isHidden) {
        return
    }

    val isIdle = state == IslandState.IDLE || content == null

    val targetWidth = when {
        isIdle -> idleHeight
        state == IslandState.COMPACT -> compactWidth
        else -> expandedWidth
    }

    val targetHeight = when {
        isIdle -> idleHeight
        state == IslandState.COMPACT -> idleHeight
        else -> expandedHeight
    }

    val targetCornerRadius = when {
        state == IslandState.EXPANDED -> 32.dp
        else -> idleHeight / 2
    }

    val targetAlpha = if (isIdle) 0f else 1f
    val targetScale = if (isIdle) 0f else 1f

    val pillSpring = spring<Dp>(
        dampingRatio = PILL_SPRING_DAMPING,
        stiffness = Spring.StiffnessMediumLow
    )
    val floatSpring = spring<Float>(
        dampingRatio = PILL_SPRING_DAMPING,
        stiffness = Spring.StiffnessMediumLow
    )

    val animatedWidth by animateDpAsState(
        targetValue = targetWidth,
        animationSpec = pillSpring,
        label = "pillWidth"
    )
    val animatedHeight by animateDpAsState(
        targetValue = targetHeight,
        animationSpec = pillSpring,
        label = "pillHeight"
    )
    val animatedCorner by animateDpAsState(
        targetValue = targetCornerRadius,
        animationSpec = pillSpring,
        label = "pillCorner"
    )
    val animatedAlpha by animateFloatAsState(
        targetValue = targetAlpha,
        animationSpec = floatSpring,
        label = "pillAlpha"
    )
    val animatedScale by animateFloatAsState(
        targetValue = targetScale,
        animationSpec = floatSpring,
        label = "pillScale"
    )

    // Hide completely when idle and shrink-to-camera animation has finished (zero animation loops).
    if (isIdle && animatedAlpha < 0.01f && animatedScale < 0.02f) {
        return
    }

    val interactionSource = remember { MutableInteractionSource() }
    val outsideInteractionSource = remember { MutableInteractionSource() }
    val isInteractive = !isIdle

    // Draw window is fixed full-width with Alignment.TopCenter; pill never moves on window relayout.
    Box(
        modifier = Modifier
            .fillMaxSize()
            .then(
                if (state == IslandState.EXPANDED) {
                    Modifier.clickable(
                        interactionSource = outsideInteractionSource,
                        indication = null,
                        onClick = onOutsideTap,
                    )
                } else {
                    Modifier
                }
            )
            .padding(top = topOffsetDp),
        contentAlignment = Alignment.TopCenter
    ) {
        val swipeActive = SwipeToSkipController.enabled &&
            isScreenOn &&
            state == IslandState.COMPACT &&
            content?.media != null
        val swipeOffsetState = if (swipeActive) {
            animateFloatAsState(
                targetValue = SwipeToSkipController.dragOffsetPx,
                animationSpec = spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMedium),
                label = "swipeSkipOffset"
            )
        } else {
            null
        }

        // Pure OLED black (#000000) with zero border, zero stroke, zero shadow, zero elevation.
        Box(
            modifier = Modifier
                .width(animatedWidth)
                .height(animatedHeight)
                .graphicsLayer {
                    alpha = animatedAlpha
                    scaleX = animatedScale
                    scaleY = animatedScale
                    translationX = when {
                        swipeOffsetState == null -> 0f
                        SwipeToSkipController.isDragging -> SwipeToSkipController.dragOffsetPx
                        else -> swipeOffsetState.value
                    }
                }
                .clip(RoundedCornerShape(animatedCorner))
                .background(OLED_BLACK)
                .then(
                    if (isInteractive) {
                        Modifier.combinedClickable(
                            interactionSource = interactionSource,
                            indication = null,
                            onClick = onTap,
                            onLongClick = onLongPress,
                        )
                    } else {
                        Modifier
                    }
                ),
            contentAlignment = Alignment.Center
        ) {
            val visualKey = state to IslandStateController.activeFeature
            Crossfade(
                targetState = visualKey,
                animationSpec = spring(
                    dampingRatio = PILL_SPRING_DAMPING,
                    stiffness = Spring.StiffnessMediumLow
                ),
                label = "pillContentCrossfade"
            ) { (currentState, _) ->
                if (content == null || currentState == IslandState.IDLE) {
                    return@Crossfade
                }

                when (currentState) {
                    IslandState.COMPACT -> when {
                        content.ringer != null -> CompactRingerContent(ringer = content.ringer)
                        content.charging != null -> CompactChargingContent(
                            charging = content.charging,
                            isScreenOn = isScreenOn
                        )
                        content.earbuds != null -> CompactEarbudsContent(earbuds = content.earbuds)
                        content.flashlight != null -> CompactFlashlightContent(
                            flashlight = content.flashlight
                        )
                        content.call != null -> CompactCallContent(
                            call = content.call,
                            isScreenOn = isScreenOn
                        )
                        content.timer != null -> CompactTimerContent(
                            timer = content.timer,
                            isScreenOn = isScreenOn,
                            isHidden = isHidden
                        )
                        content.media != null -> CompactMediaContent(
                            media = content.media,
                            idleHeight = idleHeight,
                            isScreenOn = isScreenOn,
                            isHidden = isHidden
                        )
                    }

                    IslandState.EXPANDED -> when {
                        content.call != null -> ExpandedCallContent(
                            call = content.call,
                            onActionTriggered = { interactionTick++ }
                        )
                        content.timer != null -> ExpandedTimerContent(
                            timer = content.timer,
                            isScreenOn = isScreenOn,
                            isHidden = isHidden,
                            onActionTriggered = { interactionTick++ }
                        )
                        content.flashlight != null -> ExpandedFlashlightContent(
                            flashlight = content.flashlight,
                            onInteraction = { interactionTick++ }
                        )
                        content.charging != null -> ExpandedChargingContent(
                            charging = content.charging,
                            isScreenOn = isScreenOn
                        )
                        content.media != null -> ExpandedMediaContent(
                            media = content.media,
                            isExpanded = state == IslandState.EXPANDED,
                            isScreenOn = isScreenOn,
                            onInteraction = { interactionTick++ },
                            onScrubbingChange = { scrubbing ->
                                isScrubbing = scrubbing
                                if (!scrubbing) interactionTick++
                            }
                        )
                        else -> Column(
                            modifier = Modifier.padding(horizontal = 20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Text(
                                text = content.title,
                                color = Color.White,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = content.subtitle,
                                color = Color(0xFFB0B0B0),
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Hold to open · Tap outside to close",
                                color = Color(0xFF707070),
                                fontSize = 10.sp,
                                maxLines = 1
                            )
                        }
                    }

                    IslandState.IDLE -> Unit
                }
            }
        }
    }
}
