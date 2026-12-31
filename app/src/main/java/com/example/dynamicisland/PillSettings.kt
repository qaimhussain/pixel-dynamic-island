package com.example.dynamicisland

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map

private val Context.pillSettingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "dynamic_island_settings"
)

enum class CatStyle(val label: String) {
    MALE("Male"),
    FEMALE("Female"),
}

data class PillSettings(
    val widthDp: Float = DEFAULT_WIDTH_DP,
    val heightDp: Float = DEFAULT_HEIGHT_DP,
    val verticalOffsetDp: Float = DEFAULT_VERTICAL_OFFSET_DP,
    val enableMedia: Boolean = true,
    val enableCalls: Boolean = true,
    val enableTimers: Boolean = true,
    val enableCharging: Boolean = true,
    val enableSwipeToSkip: Boolean = false,
    val enablePixelCat: Boolean = false,
    val catStyle: CatStyle = CatStyle.MALE,
) {
    companion object {
        const val DEFAULT_WIDTH_DP = 80f
        const val DEFAULT_HEIGHT_DP = 28f
        const val DEFAULT_VERTICAL_OFFSET_DP = 0f

        val WIDTH_RANGE_DP = 60f..160f
        val HEIGHT_RANGE_DP = 20f..40f
        val VERTICAL_OFFSET_RANGE_DP = -10f..20f
    }
}

object PillSettingsRepository {
    private val KEY_WIDTH_DP = floatPreferencesKey("pill_width_dp")
    private val KEY_HEIGHT_DP = floatPreferencesKey("pill_height_dp")
    private val KEY_VERTICAL_OFFSET_DP = floatPreferencesKey("pill_vertical_offset_dp")
    private val KEY_ENABLE_MEDIA = booleanPreferencesKey("enable_media")
    private val KEY_ENABLE_CALLS = booleanPreferencesKey("enable_calls")
    private val KEY_ENABLE_TIMERS = booleanPreferencesKey("enable_timers")
    private val KEY_ENABLE_CHARGING = booleanPreferencesKey("enable_charging")
    private val KEY_ENABLE_SWIPE_TO_SKIP = booleanPreferencesKey("enable_swipe_to_skip")
    private val KEY_ENABLE_PIXEL_CAT = booleanPreferencesKey("enable_pixel_cat")
    private val KEY_CAT_STYLE = stringPreferencesKey("cat_style")

    // In-process live stream updated on every slider drag frame for instant overlay feedback.
    private val _liveSettings = MutableStateFlow(PillSettings())
    val liveSettings: StateFlow<PillSettings> = _liveSettings.asStateFlow()

    fun dataStoreFlow(context: Context): Flow<PillSettings> =
        context.applicationContext.pillSettingsDataStore.data.map { prefs ->
            PillSettings(
                widthDp = (prefs[KEY_WIDTH_DP] ?: PillSettings.DEFAULT_WIDTH_DP)
                    .coerceIn(PillSettings.WIDTH_RANGE_DP),
                heightDp = (prefs[KEY_HEIGHT_DP] ?: PillSettings.DEFAULT_HEIGHT_DP)
                    .coerceIn(PillSettings.HEIGHT_RANGE_DP),
                verticalOffsetDp = (prefs[KEY_VERTICAL_OFFSET_DP]
                    ?: PillSettings.DEFAULT_VERTICAL_OFFSET_DP)
                    .coerceIn(PillSettings.VERTICAL_OFFSET_RANGE_DP),
                enableMedia = prefs[KEY_ENABLE_MEDIA] ?: true,
                enableCalls = prefs[KEY_ENABLE_CALLS] ?: true,
                enableTimers = prefs[KEY_ENABLE_TIMERS] ?: true,
                enableCharging = prefs[KEY_ENABLE_CHARGING] ?: true,
                enableSwipeToSkip = prefs[KEY_ENABLE_SWIPE_TO_SKIP] ?: false,
                enablePixelCat = prefs[KEY_ENABLE_PIXEL_CAT] ?: false,
                catStyle = prefs[KEY_CAT_STYLE]
                    ?.let { stored -> CatStyle.entries.firstOrNull { it.name == stored } }
                    ?: CatStyle.MALE,
            )
        }

    fun pushLive(settings: PillSettings) {
        _liveSettings.value = settings
    }

    suspend fun save(context: Context, settings: PillSettings) {
        val sanitized = settings.copy(
            widthDp = settings.widthDp.coerceIn(PillSettings.WIDTH_RANGE_DP),
            heightDp = settings.heightDp.coerceIn(PillSettings.HEIGHT_RANGE_DP),
            verticalOffsetDp = settings.verticalOffsetDp.coerceIn(
                PillSettings.VERTICAL_OFFSET_RANGE_DP
            ),
        )
        _liveSettings.value = sanitized
        context.applicationContext.pillSettingsDataStore.edit { prefs ->
            prefs[KEY_WIDTH_DP] = sanitized.widthDp
            prefs[KEY_HEIGHT_DP] = sanitized.heightDp
            prefs[KEY_VERTICAL_OFFSET_DP] = sanitized.verticalOffsetDp
            prefs[KEY_ENABLE_MEDIA] = sanitized.enableMedia
            prefs[KEY_ENABLE_CALLS] = sanitized.enableCalls
            prefs[KEY_ENABLE_TIMERS] = sanitized.enableTimers
            prefs[KEY_ENABLE_CHARGING] = sanitized.enableCharging
            prefs[KEY_ENABLE_SWIPE_TO_SKIP] = sanitized.enableSwipeToSkip
            prefs[KEY_ENABLE_PIXEL_CAT] = sanitized.enablePixelCat
            prefs[KEY_CAT_STYLE] = sanitized.catStyle.name
        }
    }
}
