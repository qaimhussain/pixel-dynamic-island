package com.example.dynamicisland

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {

    private var isAccessibilityEnabled by mutableStateOf(false)
    private var isNotificationAccessEnabled by mutableStateOf(false)
    private var isAudioPermissionGranted by mutableStateOf(false)
    private var pillSettings by mutableStateOf(PillSettings())
    private var showCatPreview by mutableStateOf(false)

    private val requestAudioPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        isAudioPermissionGranted = granted
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        refreshPermissionStatuses()

        lifecycleScope.launch {
            val loaded = PillSettingsRepository.dataStoreFlow(this@MainActivity).first()
            pillSettings = loaded
            PillSettingsRepository.pushLive(loaded)
        }

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    background = Color.Black,
                    surface = Color(0xFF141414),
                    primary = Color.White,
                    onPrimary = Color.Black,
                    onBackground = Color.White,
                    onSurface = Color.White,
                )
            ) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    if (showCatPreview) {
                        DreamCatPreviewScreen(
                            initialStyle = pillSettings.catStyle,
                            onStyleSelected = { style ->
                                updateAndPersist(pillSettings.copy(catStyle = style))
                            },
                            onBack = { showCatPreview = false },
                        )
                    } else {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 24.dp, vertical = 48.dp),
                        verticalArrangement = Arrangement.Top,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = "Dynamic Island",
                            style = MaterialTheme.typography.headlineMedium,
                            color = MaterialTheme.colorScheme.onBackground,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Service: ${if (IslandStateController.isServiceRunning) "Running" else "Not running"}" +
                                " · State: ${IslandStateController.state.name}" +
                                if (IslandStateController.activeFeature != IslandFeature.NONE) {
                                    " · ${IslandStateController.activeFeature.name}"
                                } else {
                                    ""
                                },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (IslandStateController.isServiceRunning) Color(0xFF34C759) else Color(0xFFFF9F0A),
                            modifier = Modifier.fillMaxWidth()
                        )

                        Spacer(modifier = Modifier.height(16.dp))
                        if (!isAccessibilityEnabled || !isNotificationAccessEnabled) {
                            val missing = buildList {
                                if (!isAccessibilityEnabled) add("Accessibility Overlay")
                                if (!isNotificationAccessEnabled) add("Notification Access")
                            }.joinToString(" & ")
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(Color(0xFF332200))
                                    .padding(14.dp)
                            ) {
                                Column {
                                    Text(
                                        text = "Action required",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color(0xFFFF9F0A)
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = "$missing is turned off. Dynamic Island won't show or receive updates until enabled below.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Color(0xFFFFD591)
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(14.dp))
                        }

                        Text(
                            text = "Setup & Permissions",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onBackground,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(modifier = Modifier.height(10.dp))

                        PermissionStatusCard(
                            title = "Accessibility Overlay",
                            description = "Draws the pill around the camera cutout. Does not read screen content.",
                            enabled = isAccessibilityEnabled,
                            actionLabel = if (isAccessibilityEnabled) "Manage" else "Enable",
                            onClick = {
                                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                            }
                        )

                        Spacer(modifier = Modifier.height(10.dp))

                        PermissionStatusCard(
                            title = "Notification Access",
                            description = "Detects active media, calls, and timers via system APIs.",
                            enabled = isNotificationAccessEnabled,
                            actionLabel = if (isNotificationAccessEnabled) "Manage" else "Enable",
                            onClick = {
                                startActivity(
                                    Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                                )
                            }
                        )

                        Spacer(modifier = Modifier.height(10.dp))

                        PermissionStatusCard(
                            title = "Beat Bars (Optional · Mic Permission)",
                            description = "Reads playback audio locally via Visualizer(0) only while the expanded player is open. No internet — nothing leaves your phone. Falls back to animated bars if off.",
                            enabled = isAudioPermissionGranted,
                            actionLabel = if (isAudioPermissionGranted) "Allowed" else "Allow",
                            onClick = {
                                if (!isAudioPermissionGranted) {
                                    requestAudioPermission.launch(Manifest.permission.RECORD_AUDIO)
                                }
                            }
                        )

                        Spacer(modifier = Modifier.height(24.dp))
                        HorizontalDivider(color = Color(0xFF262626))
                        Spacer(modifier = Modifier.height(16.dp))

                        Text(
                            text = "Pill Size & Position",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onBackground,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(modifier = Modifier.height(10.dp))

                        // Inline live preview matching the real overlay sliders in real time.
                        LivePillPreviewCard(settings = pillSettings)

                        Spacer(modifier = Modifier.height(14.dp))

                        SettingSlider(
                            label = "Pill width",
                            valueText = "${pillSettings.widthDp.roundToInt()} dp",
                            value = pillSettings.widthDp,
                            valueRange = PillSettings.WIDTH_RANGE_DP,
                            onValueChange = { updated ->
                                updateLive(pillSettings.copy(widthDp = updated))
                            },
                            onValueChangeFinished = { persistCurrent() }
                        )

                        SettingSlider(
                            label = "Pill height",
                            valueText = "${pillSettings.heightDp.roundToInt()} dp",
                            value = pillSettings.heightDp,
                            valueRange = PillSettings.HEIGHT_RANGE_DP,
                            onValueChange = { updated ->
                                updateLive(pillSettings.copy(heightDp = updated))
                            },
                            onValueChangeFinished = { persistCurrent() }
                        )

                        SettingSlider(
                            label = "Vertical offset",
                            valueText = "${formatSigned(pillSettings.verticalOffsetDp.roundToInt())} dp",
                            value = pillSettings.verticalOffsetDp,
                            valueRange = PillSettings.VERTICAL_OFFSET_RANGE_DP,
                            onValueChange = { updated ->
                                updateLive(pillSettings.copy(verticalOffsetDp = updated))
                            },
                            onValueChangeFinished = { persistCurrent() }
                        )

                        TextButton(
                            onClick = {
                                val defaults = PillSettings()
                                updateAndPersist(defaults)
                            },
                            modifier = Modifier.align(Alignment.End)
                        ) {
                            Text("Reset to defaults")
                        }

                        Spacer(modifier = Modifier.height(12.dp))
                        HorizontalDivider(color = Color(0xFF262626))
                        Spacer(modifier = Modifier.height(16.dp))

                        Text(
                            text = "Features",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onBackground,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(modifier = Modifier.height(8.dp))

                        FeatureToggleRow(
                            title = "Calls",
                            subtitle = "Incoming and ongoing call notifications",
                            checked = pillSettings.enableCalls,
                            onCheckedChange = { checked ->
                                updateAndPersist(pillSettings.copy(enableCalls = checked))
                            }
                        )
                        FeatureToggleRow(
                            title = "Timers",
                            subtitle = "Running countdown timer notifications",
                            checked = pillSettings.enableTimers,
                            onCheckedChange = { checked ->
                                updateAndPersist(pillSettings.copy(enableTimers = checked))
                            }
                        )
                        FeatureToggleRow(
                            title = "Music & Media",
                            subtitle = "Album art, equalizer, and playback controls",
                            checked = pillSettings.enableMedia,
                            onCheckedChange = { checked ->
                                updateAndPersist(pillSettings.copy(enableMedia = checked))
                            }
                        )
                        FeatureToggleRow(
                            title = "Charging",
                            subtitle = "3-second battery indicator on power connect",
                            checked = pillSettings.enableCharging,
                            onCheckedChange = { checked ->
                                updateAndPersist(pillSettings.copy(enableCharging = checked))
                            }
                        )
                        FeatureToggleRow(
                            title = "Swipe to Skip",
                            subtitle = "Swipe left/right on compact music pill to skip tracks",
                            checked = pillSettings.enableSwipeToSkip,
                            onCheckedChange = { checked ->
                                updateAndPersist(pillSettings.copy(enableSwipeToSkip = checked))
                            }
                        )
                        FeatureToggleRow(
                            title = "Pixel cat",
                            subtitle = "Tiny cat with ball while music plays (replaces bars)",
                            checked = pillSettings.enablePixelCat,
                            onCheckedChange = { checked ->
                                updateAndPersist(pillSettings.copy(enablePixelCat = checked))
                            }
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                Text(
                                    text = "Cat style",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = Color.White,
                                )
                                Text(
                                    text = "Female adds a cute pink collar around the neck",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color(0xFF8E8E93),
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                CatStyle.entries.forEach { style ->
                                    if (pillSettings.catStyle == style) {
                                        Button(
                                            onClick = { updateAndPersist(pillSettings.copy(catStyle = style)) }
                                        ) { Text(style.label) }
                                    } else {
                                        OutlinedButton(
                                            onClick = { updateAndPersist(pillSettings.copy(catStyle = style)) }
                                        ) { Text(style.label) }
                                    }
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = { showCatPreview = true },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Preview Cat Scenes")
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = {
                                startActivity(Intent(Settings.ACTION_DREAM_SETTINGS))
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Charging Screen Saver Settings")
                        }

                        Spacer(modifier = Modifier.height(20.dp))
                        HorizontalDivider(color = Color(0xFF262626))
                        Spacer(modifier = Modifier.height(16.dp))

                        Text(
                            text = "Preview States",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onBackground,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = {
                                    IslandStateController.showCompact(
                                        IslandContent(
                                            title = "Dynamic Island",
                                            subtitle = "Preview activity from app",
                                            sourcePackage = packageName
                                        )
                                    )
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Compact")
                            }
                            OutlinedButton(
                                onClick = {
                                    if (IslandStateController.content == null) {
                                        IslandStateController.showCompact(
                                            IslandContent(
                                                title = "Dynamic Island",
                                                subtitle = "Preview activity from app",
                                                sourcePackage = packageName
                                            )
                                        )
                                    }
                                    IslandStateController.expand()
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Expanded")
                            }
                            OutlinedButton(
                                onClick = { IslandStateController.clearToIdle() },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Idle")
                            }
                        }

                        Spacer(modifier = Modifier.height(20.dp))
                        Text(
                            text = "No internet · No analytics · No polling · Stored locally with DataStore",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFF707070)
                        )
                    }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPermissionStatuses()
    }

    private fun updateLive(next: PillSettings) {
        pillSettings = next
        PillSettingsRepository.pushLive(next)
    }

    private fun persistCurrent() {
        val snapshot = pillSettings
        lifecycleScope.launch {
            PillSettingsRepository.save(this@MainActivity, snapshot)
        }
    }

    private fun updateAndPersist(next: PillSettings) {
        pillSettings = next
        PillSettingsRepository.pushLive(next)
        lifecycleScope.launch {
            PillSettingsRepository.save(this@MainActivity, next)
        }
    }

    private fun refreshPermissionStatuses() {
        isAccessibilityEnabled = isComponentEnabledInSecureSetting(
            context = this,
            settingKey = Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            serviceClass = DynamicIslandService::class.java
        )
        isNotificationAccessEnabled = isComponentEnabledInSecureSetting(
            context = this,
            settingKey = "enabled_notification_listeners",
            serviceClass = IslandNotificationListenerService::class.java
        )
        isAudioPermissionGranted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }
}

@Composable
private fun LivePillPreviewCard(settings: PillSettings) {
    val previewWidth = settings.widthDp.coerceIn(PillSettings.WIDTH_RANGE_DP).dp
    val previewHeight = settings.heightDp.coerceIn(PillSettings.HEIGHT_RANGE_DP).dp
    val topY = (31f - (previewHeight.value / 2f) + settings.verticalOffsetDp)
        .coerceAtLeast(4f)
        .dp

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(92.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xFF1C1C1E)),
        contentAlignment = Alignment.TopCenter
    ) {
        // Reference cutout center dot inside the simulated status bar area.
        Box(
            modifier = Modifier
                .padding(top = 24.dp)
                .size(14.dp)
                .clip(CircleShape)
                .background(Color(0xFF3A3A3C))
        )
        // Live pill responding immediately to slider drags (minimum 4dp gap from top).
        Box(
            modifier = Modifier
                .padding(top = topY)
                .width(previewWidth)
                .height(previewHeight)
                .clip(RoundedCornerShape(previewHeight / 2))
                .background(Color.Black),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .size(12.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF1A1A1A))
            )
        }
    }
}

@Composable
private fun FeatureToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = Color.White
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFF8E8E93)
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange
        )
    }
}

@Composable
private fun PermissionStatusCard(
    title: String,
    description: String,
    enabled: Boolean,
    actionLabel: String,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xFF141414))
            .padding(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(if (enabled) Color(0xFF34C759) else Color(0xFFFF9F0A))
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = Color.White
                )
            }
            Text(
                text = if (enabled) "Enabled" else "Off",
                style = MaterialTheme.typography.labelMedium,
                color = if (enabled) Color(0xFF34C759) else Color(0xFFFF9F0A)
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = description,
            style = MaterialTheme.typography.bodySmall,
            color = Color(0xFF9E9E9E)
        )
        Spacer(modifier = Modifier.height(12.dp))
        Button(
            onClick = onClick,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(actionLabel)
        }
    }
}

@Composable
private fun SettingSlider(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = Color(0xFFD0D0D0)
            )
            Text(
                text = valueText,
                style = MaterialTheme.typography.bodySmall,
                color = Color.White
            )
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            valueRange = valueRange
        )
        Spacer(modifier = Modifier.height(8.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DreamCatPreviewScreen(
    initialStyle: CatStyle,
    onStyleSelected: (CatStyle) -> Unit,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)

    var selectedScene by remember { mutableStateOf<DreamCatScene?>(DreamCatScene.BALL) }
    var liveActiveScene by remember { mutableStateOf(DreamCatScene.BALL) }
    var dimPreview by remember { mutableStateOf(false) }
    var previewStyle by remember(initialStyle) { mutableStateOf(initialStyle) }
    var musicPreviewMode by remember { mutableStateOf(0) } // 0=Off, 1=90 BPM Vibe, 2=Paused

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF000000))
            .padding(horizontal = 24.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                TextButton(onClick = onBack) {
                    Text("Back", color = Color(0xFFD0D0D0))
                }
                Text(
                    text = "Cat Scene Preview",
                    style = MaterialTheme.typography.titleMedium,
                    color = Color(0xFFE8E8ED),
                )
                TextButton(onClick = { dimPreview = !dimPreview }) {
                    Text(
                        text = if (dimPreview) "Dim" else "Bright",
                        color = if (dimPreview) Color(0xFF8E8E93) else Color.White,
                    )
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CatStyle.entries.forEach { style ->
                    if (previewStyle == style) {
                        Button(onClick = {
                            previewStyle = style
                            onStyleSelected(style)
                        }) { Text(style.label) }
                    } else {
                        OutlinedButton(onClick = {
                            previewStyle = style
                            onStyleSelected(style)
                        }) { Text(style.label, color = Color.White) }
                    }
                }
                OutlinedButton(
                    onClick = { musicPreviewMode = (musicPreviewMode + 1) % 3 }
                ) {
                    Text(
                        text = when (musicPreviewMode) {
                            1 -> "Vibe: 90 BPM"
                            2 -> "Vibe: Paused"
                            else -> "Vibe: Off"
                        },
                        color = Color.White,
                    )
                }
            }
        }

        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                modifier = Modifier
                    .width(240.dp)
                    .height(140.dp),
                contentAlignment = Alignment.Center,
            ) {
                DreamPixelCat(
                    active = true,
                    dimMode = dimPreview,
                    catStyle = previewStyle,
                    forcedScene = selectedScene,
                    isMusicPlaying = musicPreviewMode == 1,
                    isMusicPaused = musicPreviewMode == 2,
                    hasRealAudio = false,
                    width = 240.dp,
                    onSceneChanged = { liveActiveScene = it },
                )
            }
            Spacer(modifier = Modifier.height(12.dp))
            val modeLabel = when (musicPreviewMode) {
                1 -> "90 BPM vibe"
                2 -> "Paused sit"
                else -> if (selectedScene == null) "Auto (${liveActiveScene.label})" else selectedScene!!.label
            }
            Text(
                text = "32x24 · ${previewStyle.label} · 7 fps calm · $modeLabel · ${if (dimPreview) "Dim" else "Bright"}",
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFF6E6E75),
            )
        }

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (selectedScene == null) {
                Button(onClick = { selectedScene = null; musicPreviewMode = 0 }) {
                    Text("Auto")
                }
            } else {
                OutlinedButton(onClick = { selectedScene = null; musicPreviewMode = 0 }) {
                    Text("Auto", color = Color.White)
                }
            }
            DreamCatScene.entries.forEach { scene ->
                val isSelected = scene == selectedScene && musicPreviewMode == 0
                if (isSelected) {
                    Button(onClick = { selectedScene = scene; musicPreviewMode = 0 }) {
                        Text(scene.label)
                    }
                } else {
                    OutlinedButton(onClick = { selectedScene = scene; musicPreviewMode = 0 }) {
                        Text(scene.label, color = Color.White)
                    }
                }
            }
        }
    }
}

private fun formatSigned(value: Int): String =
    if (value > 0) "+$value" else "$value"

private fun isComponentEnabledInSecureSetting(
    context: Context,
    settingKey: String,
    serviceClass: Class<*>,
): Boolean {
    val expected = ComponentName(context, serviceClass)
    val enabledServices = Settings.Secure.getString(
        context.contentResolver,
        settingKey
    ) ?: return false

    return enabledServices.split(':')
        .mapNotNull { ComponentName.unflattenFromString(it) }
        .any { it == expected }
}
