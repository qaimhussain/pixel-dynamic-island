package com.example.dynamicisland

import android.app.PendingIntent
import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

enum class IslandState {
    IDLE,
    COMPACT,
    EXPANDED,
}

enum class IslandFeature {
    NONE,
    CALL,
    TIMER,
    CHARGING,
    EARBUDS,
    FLASHLIGHT,
    RINGER,
    MUSIC,
    PREVIEW,
}

data class MediaPlaybackInfo(
    val trackId: String,
    val title: String,
    val artist: String,
    val albumArt: Bitmap?,
    val accentColorArgb: Int,
    val secondaryColorArgb: Int,
    val isPlaying: Boolean,
    val canSeek: Boolean,
    val canSkipNext: Boolean,
    val canSkipPrevious: Boolean,
    val durationMs: Long,
    val positionMs: Long,
    val playbackSpeed: Float,
    val lastPositionUpdateElapsedMs: Long,
    val onPrevious: () -> Unit,
    val onPlayPause: () -> Unit,
    val onNext: () -> Unit,
    val onSeekTo: (Long) -> Unit,
)

data class CallInfo(
    val notificationKey: String,
    val callerName: String,
    val statusText: String,
    val isIncoming: Boolean,
    val startedAtWallMs: Long?,
    val primaryActionLabel: String?,
    val primaryActionIntent: PendingIntent?,
    val secondaryActionLabel: String?,
    val secondaryActionIntent: PendingIntent?,
)

data class TimerAction(
    val label: String,
    val intent: PendingIntent,
)

data class TimerInfo(
    val notificationKey: String,
    val label: String,
    val targetWallMs: Long,
    val isCountDown: Boolean,
    val isStopwatch: Boolean,
    val hasLiveClock: Boolean,
    val isPaused: Boolean,
    val pausedText: String?,
    val postedWallMs: Long,
    val receivedWallMs: Long,
    val actions: List<TimerAction>,
)

data class ChargingInfo(
    val batteryPercent: Int,
    val isFastCharging: Boolean,
)

data class EarbudsInfo(
    val deviceName: String,
)

data class FlashlightInfo(
    val isOn: Boolean,
    val isTransientToggle: Boolean,
    val strengthLevel: Int,
    val maxStrengthLevel: Int,
    val onTurnOff: () -> Unit,
    val onToggle: () -> Unit,
    val onSetStrength: (Int) -> Unit,
)

enum class RingerModeType {
    SILENT,
    VIBRATE,
    RING,
}

data class RingerInfo(
    val mode: RingerModeType,
)

data class IslandContent(
    val title: String,
    val subtitle: String,
    val sourcePackage: String? = null,
    val contentIntent: PendingIntent? = null,
    val media: MediaPlaybackInfo? = null,
    val call: CallInfo? = null,
    val timer: TimerInfo? = null,
    val charging: ChargingInfo? = null,
    val earbuds: EarbudsInfo? = null,
    val flashlight: FlashlightInfo? = null,
    val ringer: RingerInfo? = null,
)

/**
 * Single native StateFlow-backed island state manager.
 *
 * Uses pure [resolveIslandDisplay] + [distinctUntilChanged] so Compose only redraws
 * when the single winning [main] state actually changes.
 */
object IslandStateController {
    private const val ID_CALL = "call"
    private const val ID_TIMER = "timer"
    private const val ID_TEMP = "temp"
    private const val ID_MUSIC = "music"
    private const val ID_TORCH = "torch"
    private const val ID_PREVIEW = "preview"

    private data class InternalState(
        val call: IslandContent? = null,
        val timer: IslandContent? = null,
        val temp: IslandContent? = null,
        val tempExpiresAtMs: Long? = null,
        val tempToken: Long = 0L,
        val music: IslandContent? = null,
        val torch: IslandContent? = null,
        val preview: IslandContent? = null,
        val expandedId: String? = null,
        val pausedMusicCollapsed: Boolean = false,
        val nowMs: Long = 0L,
    )

    private val _internal = MutableStateFlow(InternalState())

    val displayFlow: Flow<IslandDisplay> = _internal
        .map { snap -> resolveIslandDisplay(toSnapshot(snap)) }
        .distinctUntilChanged()

    var state by mutableStateOf(IslandState.IDLE)
        private set

    var display by mutableStateOf(IslandDisplay())
        private set

    var content by mutableStateOf<IslandContent?>(null)
        private set

    var tempEvent by mutableStateOf<IslandContent?>(null)
        private set

    var tempDurationMs by mutableStateOf(0L)
        private set

    var tempToken by mutableStateOf(0L)
        private set

    var isServiceRunning by mutableStateOf(false)
        private set

    var isDreaming by mutableStateOf(false)
        private set

    var isUnlocked by mutableStateOf(true)
        private set

    private val _dreamingFlow = MutableStateFlow(false)
    val dreamingFlow: StateFlow<Boolean> = _dreamingFlow.asStateFlow()

    private var callsEnabled = true
    private var timersEnabled = true
    private var chargingEnabled = true
    private var mediaEnabled = true

    fun markServiceRunning(running: Boolean) {
        isServiceRunning = running
    }

    fun markUnlocked(unlocked: Boolean) {
        isUnlocked = unlocked
    }

    fun markDreaming(dreaming: Boolean) {
        if (isDreaming == dreaming && _dreamingFlow.value == dreaming) return
        isDreaming = dreaming
        _dreamingFlow.value = dreaming
        if (dreaming && state == IslandState.EXPANDED) {
            collapse()
        }
    }

    val activeFeature: IslandFeature
        get() = featureOf(content)

    val isMediaActive: Boolean
        get() = _internal.value.music != null

    fun applyFeatureToggles(settings: PillSettings) {
        callsEnabled = settings.enableCalls
        timersEnabled = settings.enableTimers
        chargingEnabled = settings.enableCharging
        mediaEnabled = settings.enableMedia
        SwipeToSkipController.applyEnabled(settings.enableSwipeToSkip)
        PixelCatController.applyEnabled(settings.enablePixelCat)
        PixelCatController.applyStyle(settings.catStyle)

        updateInternal { cur ->
            cur.copy(
                call = if (callsEnabled) cur.call else null,
                timer = if (timersEnabled) cur.timer else null,
                temp = if (!chargingEnabled && cur.temp?.charging != null) null else cur.temp,
                tempExpiresAtMs = if (!chargingEnabled && cur.temp?.charging != null) null else cur.tempExpiresAtMs,
                music = if (mediaEnabled) cur.music else null,
            )
        }
    }

    fun showTemporary(item: IslandContent, durationMs: Long) {
        val now = System.currentTimeMillis()
        updateInternal { cur ->
            val nextToken = cur.tempToken + 1L
            tempToken = nextToken
            tempDurationMs = durationMs
            tempEvent = item
            cur.copy(
                temp = item,
                tempExpiresAtMs = now + durationMs,
                tempToken = nextToken,
                nowMs = now,
            )
        }
    }

    fun clearTemporary(token: Long) {
        updateInternal { cur ->
            if (cur.tempToken != token || cur.temp == null) return@updateInternal cur
            tempEvent = null
            tempDurationMs = 0L
            cur.copy(
                temp = null,
                tempExpiresAtMs = null,
                nowMs = System.currentTimeMillis(),
            )
        }
    }

    fun dismissCurrentTemporary() {
        clearTemporary(_internal.value.tempToken)
    }

    fun setCall(item: IslandContent?) {
        updateInternal { cur ->
            cur.copy(call = if (callsEnabled) item else null)
        }
    }

    fun clearCallByKey(notificationKey: String) {
        updateInternal { cur ->
            if (cur.call?.call?.notificationKey == notificationKey) {
                cur.copy(
                    call = null,
                    expandedId = if (cur.expandedId == ID_CALL) null else cur.expandedId,
                )
            } else {
                cur
            }
        }
    }

    fun setTimer(item: IslandContent?) {
        updateInternal { cur ->
            cur.copy(timer = if (timersEnabled) item else null)
        }
    }

    fun clearTimerByKey(notificationKey: String) {
        updateInternal { cur ->
            if (cur.timer?.timer?.notificationKey == notificationKey) {
                cur.copy(
                    timer = null,
                    expandedId = if (cur.expandedId == ID_TIMER) null else cur.expandedId,
                )
            } else {
                cur
            }
        }
    }

    fun showCharging(info: ChargingInfo) {
        if (!chargingEnabled) return
        showTemporary(
            item = IslandContent(
                title = "Charging",
                subtitle = "${info.batteryPercent}%",
                charging = info,
            ),
            durationMs = 3_000L,
        )
    }

    fun clearCharging() {
        if (_internal.value.temp?.charging != null) {
            clearTemporary(_internal.value.tempToken)
        }
    }

    fun showRingerMode(mode: RingerModeType) {
        val label = when (mode) {
            RingerModeType.SILENT -> "Silent"
            RingerModeType.VIBRATE -> "Vibrate"
            RingerModeType.RING -> "Ring"
        }
        showTemporary(
            item = IslandContent(
                title = label,
                subtitle = "Ringer mode",
                ringer = RingerInfo(mode = mode),
            ),
            durationMs = 2_000L,
        )
    }

    fun showEarbudsConnected(deviceName: String) {
        showTemporary(
            item = IslandContent(
                title = deviceName,
                subtitle = "Connected",
                earbuds = EarbudsInfo(deviceName = deviceName),
            ),
            durationMs = 3_000L,
        )
    }

    fun setFlashlightState(
        isOn: Boolean,
        strengthLevel: Int,
        maxStrengthLevel: Int,
        onTurnOff: () -> Unit,
        onToggle: () -> Unit,
        onSetStrength: (Int) -> Unit,
        popTransient: Boolean = true,
    ) {
        val nextTorch = if (isOn) {
            IslandContent(
                title = "Flashlight On",
                subtitle = "Tap to adjust",
                flashlight = FlashlightInfo(
                    isOn = true,
                    isTransientToggle = false,
                    strengthLevel = strengthLevel,
                    maxStrengthLevel = maxStrengthLevel,
                    onTurnOff = onTurnOff,
                    onToggle = onToggle,
                    onSetStrength = onSetStrength,
                ),
            )
        } else {
            null
        }
        updateInternal { cur ->
            cur.copy(
                torch = nextTorch,
                expandedId = if (!isOn && cur.expandedId == ID_TORCH) null else cur.expandedId,
            )
        }
        if (popTransient) {
            showTemporary(
                item = IslandContent(
                    title = if (isOn) "Flashlight On" else "Flashlight Off",
                    subtitle = if (isOn) "Tap to adjust" else "",
                    flashlight = FlashlightInfo(
                        isOn = isOn,
                        isTransientToggle = true,
                        strengthLevel = strengthLevel,
                        maxStrengthLevel = maxStrengthLevel,
                        onTurnOff = onTurnOff,
                        onToggle = onToggle,
                        onSetStrength = onSetStrength,
                    ),
                ),
                durationMs = 2_000L,
            )
        }
    }

    fun updateFlashlightStrength(
        strengthLevel: Int,
        maxStrengthLevel: Int,
        onTurnOff: () -> Unit,
        onToggle: () -> Unit,
        onSetStrength: (Int) -> Unit,
    ) {
        updateInternal { cur ->
            val current = cur.torch ?: return@updateInternal cur
            cur.copy(
                torch = current.copy(
                    flashlight = FlashlightInfo(
                        isOn = true,
                        isTransientToggle = false,
                        strengthLevel = strengthLevel,
                        maxStrengthLevel = maxStrengthLevel,
                        onTurnOff = onTurnOff,
                        onToggle = onToggle,
                        onSetStrength = onSetStrength,
                    )
                )
            )
        }
    }

    fun clearFlashlight() {
        updateInternal { cur ->
            cur.copy(
                torch = null,
                expandedId = if (cur.expandedId == ID_TORCH) null else cur.expandedId,
            )
        }
    }

    fun updateMedia(item: IslandContent) {
        if (!mediaEnabled) return
        updateInternal { cur ->
            val nowPlaying = item.media?.isPlaying == true
            val wasPausedCollapsed = cur.pausedMusicCollapsed
            cur.copy(
                music = item,
                pausedMusicCollapsed = if (nowPlaying) false else wasPausedCollapsed,
            )
        }
    }

    fun collapsePausedMediaToIdle() {
        updateInternal { cur ->
            if (cur.music?.media?.isPlaying == false) {
                cur.copy(pausedMusicCollapsed = true, expandedId = if (cur.expandedId == ID_MUSIC) null else cur.expandedId)
            } else {
                cur
            }
        }
    }

    fun clearMedia() {
        updateInternal { cur ->
            cur.copy(
                music = null,
                pausedMusicCollapsed = false,
                expandedId = if (cur.expandedId == ID_MUSIC) null else cur.expandedId,
            )
        }
    }

    fun clearNotifications() {
        updateInternal { cur ->
            cur.copy(
                call = null,
                timer = null,
                expandedId = if (cur.expandedId == ID_CALL || cur.expandedId == ID_TIMER) null else cur.expandedId,
            )
        }
    }

    fun showCompact(item: IslandContent) {
        updateInternal { cur -> cur.copy(preview = item, expandedId = null) }
    }

    fun expand() {
        val current = _internal.value
        val curDisplay = resolveIslandDisplay(toSnapshot(current))
        val target = curDisplay.main ?: return
        // If tapping during a 2s flashlight ON pop, jump straight into ongoing torch card.
        val promotedId = if (target.id == ID_TEMP && current.temp?.flashlight?.isOn == true && current.torch != null) {
            ID_TORCH
        } else if (target.id == ID_TEMP) {
            return
        } else {
            target.id
        }
        updateInternal { cur ->
            cur.copy(
                temp = if (promotedId == ID_TORCH) null else cur.temp,
                tempExpiresAtMs = if (promotedId == ID_TORCH) null else cur.tempExpiresAtMs,
                expandedId = promotedId,
            )
        }
    }

    fun collapse() {
        updateInternal { cur -> cur.copy(expandedId = null) }
    }

    fun clearToIdle() {
        tempEvent = null
        tempDurationMs = 0L
        updateInternal { cur ->
            cur.copy(preview = null, temp = null, tempExpiresAtMs = null, expandedId = null)
        }
    }

    private fun updateInternal(transform: (InternalState) -> InternalState) {
        val now = System.currentTimeMillis()
        val updated = transform(_internal.value.copy(nowMs = now))
        // Drop any expired temp event permanently so it never replays.
        val cleaned = if (updated.temp != null && updated.tempExpiresAtMs != null && updated.tempExpiresAtMs <= now) {
            tempEvent = null
            tempDurationMs = 0L
            updated.copy(temp = null, tempExpiresAtMs = null)
        } else {
            updated
        }
        _internal.value = cleaned
        publishSnapshot(cleaned)
    }

    private fun publishSnapshot(snap: InternalState) {
        val nextDisplay = resolveIslandDisplay(toSnapshot(snap))
        display = nextDisplay
        content = contentForId(snap, nextDisplay.main?.id)
        val newState = when {
            nextDisplay.main == null -> IslandState.IDLE
            snap.expandedId != null && nextDisplay.main.id == snap.expandedId -> IslandState.EXPANDED
            else -> IslandState.COMPACT
        }
        state = newState
    }

    private fun toSnapshot(snap: InternalState): PrioritySnapshot {
        val list = ArrayList<PriorityEntry>(6)
        snap.call?.call?.let { call ->
            list.add(
                PriorityEntry(
                    id = ID_CALL,
                    kind = if (call.isIncoming) PriorityKind.INCOMING_CALL else PriorityKind.ONGOING_CALL,
                )
            )
        }
        snap.timer?.timer?.let { timer ->
            val urgent = isTimerUrgent(timer, snap.nowMs)
            list.add(
                PriorityEntry(
                    id = ID_TIMER,
                    kind = if (urgent) PriorityKind.TIMER_URGENT else PriorityKind.TIMER_OR_STOPWATCH,
                )
            )
        }
        snap.temp?.let {
            list.add(
                PriorityEntry(
                    id = ID_TEMP,
                    kind = PriorityKind.TEMP_EVENT,
                    expiresAtMs = snap.tempExpiresAtMs,
                )
            )
        }
        if (snap.music != null && !snap.pausedMusicCollapsed) {
            list.add(PriorityEntry(id = ID_MUSIC, kind = PriorityKind.MUSIC))
        }
        snap.torch?.let {
            list.add(PriorityEntry(id = ID_TORCH, kind = PriorityKind.TORCH_ON))
        }
        snap.preview?.let {
            list.add(PriorityEntry(id = ID_PREVIEW, kind = PriorityKind.PREVIEW))
        }
        return PrioritySnapshot(
            entries = list,
            expandedEntryId = snap.expandedId,
            nowMs = snap.nowMs,
        )
    }

    private fun isTimerUrgent(timer: TimerInfo, nowMs: Long): Boolean {
        if (timer.isStopwatch || !timer.isCountDown || timer.isPaused || !timer.hasLiveClock) return false
        val remaining = timer.targetWallMs - nowMs
        return remaining <= 10_000L
    }

    private fun contentForId(snap: InternalState, id: String?): IslandContent? = when (id) {
        ID_CALL -> snap.call
        ID_TIMER -> snap.timer
        ID_TEMP -> snap.temp
        ID_MUSIC -> snap.music
        ID_TORCH -> snap.torch
        ID_PREVIEW -> snap.preview
        else -> null
    }

    private fun featureOf(item: IslandContent?): IslandFeature = when {
        item == null -> IslandFeature.NONE
        item.call != null -> IslandFeature.CALL
        item.timer != null -> IslandFeature.TIMER
        item.charging != null -> IslandFeature.CHARGING
        item.earbuds != null -> IslandFeature.EARBUDS
        item.flashlight != null -> IslandFeature.FLASHLIGHT
        item.ringer != null -> IslandFeature.RINGER
        item.media != null -> IslandFeature.MUSIC
        else -> IslandFeature.PREVIEW
    }
}
