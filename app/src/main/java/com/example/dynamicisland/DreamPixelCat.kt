package com.example.dynamicisland

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

internal const val DREAM_CAT_SPRITE_W = 32
internal const val DREAM_CAT_SPRITE_H = 24

private const val STAGE_W = 64
private const val STAGE_H = 28
private const val FLOOR_ROW = 24 // Sprite row 22 sits on stage row 24.

private const val SCENE_MIN_MS = 15_000L
private const val SCENE_MAX_MS = 20_000L
private const val SLEEP_DURATION_MS = 10_000L
private const val SLEEP_COOLDOWN_MS = 180_000L // Sleep rarely (at most once every 3 minutes).

private const val NS_PER_SEC = 1_000_000_000L
private const val MOVE_FRAME_INTERVAL_NS = NS_PER_SEC / 30L      // 30 fps only while smoothly translating.
private const val SPRITE_FRAME_INTERVAL_NS = NS_PER_SEC / 7L     // Calm 7 fps (within 6-8 fps spec).
private const val SLEEP_FRAME_INTERVAL_NS = NS_PER_SEC / 4L      // Extra-calm cadence while sleeping.
private const val SPRITE_ANIM_FPS = 7f
private const val PROP_FADE_SEC = 0.85f                          // Soft calm transition between scenes.
private const val WALK_SPEED_COLS_PER_SEC = 10f                  // Gentle stroll speed.

// Music vibe timing: max 1 small move per beat, smooth 90 BPM fallback.
private const val MIN_BEAT_INTERVAL_SEC = 0.50f
private const val FALLBACK_90_BPM_INTERVAL_SEC = 60f / 90f       // 0.667s
private const val VIBE_PULSE_HOLD_SEC = 0.28f

// Small center roaming bounds (no crossing the whole screen).
private const val CENTER_WALK_MIN_COL = 12f
private const val CENTER_WALK_MAX_COL = 20f

/**
 * All 7 pixel-art scenes for the charging screen saver cat.
 * Every object (cat, ball, fish, bowl, box, cushion, "z", optional bow tie) shares
 * the exact same nearest-neighbor pixel scale with cached bitmaps and zero anti-aliasing.
 * White/grey on pure OLED black (#000000); warm orange = fish ONLY; pink = female bow tie ONLY.
 */
enum class DreamCatScene(val label: String) {
    BALL("Ball"),
    FISH_BOWL("Fish Bowl"),
    BOX("Box"),
    STRETCH("Stretch"),
    WALK_ACROSS("Walk"),
    LICK_PAW("Lick Paw"),
    SLEEP("Sleep"),
}

// ---------------------------------------------------------------------------
// Palette & Bitmap cache (baked ONCE per (dimMode, catStyle) — zero per-frame allocations)
// ---------------------------------------------------------------------------

private data class DreamPalette(
    val white: Int,
    val grey: Int,
    val darkGrey: Int,
    val glint: Int,
    val eye: Int,
    val fishOrange: Int,
    val fishFinOrange: Int,
    val bowPink: Int,
    val bowKnot: Int,
)

private fun dreamPalette(dimMode: Boolean): DreamPalette = if (dimMode) {
    DreamPalette(
        white = 0xFF9A9AA4.toInt(),
        grey = 0xFF66666F.toInt(),
        darkGrey = 0xFF3E3E46.toInt(),
        glint = 0xFF565660.toInt(),
        eye = 0xFF0A0A0D.toInt(),
        fishOrange = 0xFFC4682E.toInt(),
        fishFinOrange = 0xFF8C481E.toInt(),
        bowPink = 0xFFB06882.toInt(),
        bowKnot = 0xFF864860.toInt(),
    )
} else {
    DreamPalette(
        white = 0xFFE6E6EC.toInt(),
        grey = 0xFFA0A0AA.toInt(),
        darkGrey = 0xFF686872.toInt(),
        glint = 0xFF8C8C98.toInt(),
        eye = 0xFF0A0A0D.toInt(),
        fishOrange = 0xFFFF8838.toInt(),
        fishFinOrange = 0xFFCC6422.toInt(),
        bowPink = 0xFFF28FB0.toInt(),
        bowKnot = 0xFFC86486.toInt(),
    )
}

private data class SpriteWithBow(
    val grid: Array<String>,
    val bowCol: Int?, // null when neck is hidden inside box
    val bowRow: Int?,
)

// Stamps a crisp 1px pink pixel collar strap across the neck fur (with a tiny 1px pendant dot below)
// strictly for Female style. Stops at body edges so it never floats in empty space.
private fun applyCollarStrap(
    grid: Array<String>,
    neckCol: Int?,
    neckRow: Int?,
    maxHalfWidth: Int = 5,
    withCharm: Boolean = true,
): Array<String> {
    if (neckCol == null || neckRow == null) return grid
    val h = grid.size
    val w = grid[0].length
    if (neckRow !in 0 until h || neckCol !in 0 until w) return grid
    val buf = Array(h) { r -> grid[r].toCharArray() }

    fun isNeckPixel(ch: Char) = ch == 'W' || ch == 'G' || ch == 'D'

    // Expand left/right strictly inside the cat's neck/body fur.
    var left = neckCol
    while (left > 0 && (neckCol - left) < maxHalfWidth && isNeckPixel(buf[neckRow][left - 1])) {
        left--
    }
    var right = neckCol
    while (right < w - 1 && (right - neckCol) < maxHalfWidth && isNeckPixel(buf[neckRow][right + 1])) {
        right++
    }
    for (c in left..right) {
        buf[neckRow][c] = 'P'
    }
    // Tiny 1px deeper-pink charm dot directly under the strap center.
    if (withCharm && neckRow + 1 < h && isNeckPixel(buf[neckRow + 1][neckCol])) {
        buf[neckRow + 1][neckCol] = 'K'
    }
    return Array(h) { r -> String(buf[r]) }
}

private fun bakeBitmap(grid: Array<String>, palette: DreamPalette, flipX: Boolean = false): Pair<Bitmap, ImageBitmap> {
    val h = grid.size
    val w = grid[0].length
    val pixels = IntArray(w * h)
    for (r in 0 until h) {
        val row = grid[r]
        val rowOffset = r * w
        for (c in 0 until w) {
            val argb = when (row[c]) {
                'W' -> palette.white
                'G' -> palette.grey
                'D' -> palette.darkGrey
                'S' -> palette.glint
                'E' -> palette.eye
                'O' -> palette.fishOrange
                'F' -> palette.fishFinOrange
                'P' -> palette.bowPink
                'K' -> palette.bowKnot
                else -> 0x00000000
            }
            val dstCol = if (flipX) (w - 1 - c) else c
            pixels[rowOffset + dstCol] = argb
        }
    }
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    bmp.setPixels(pixels, 0, w, 0, 0, w, h)
    return bmp to bmp.asImageBitmap()
}

/**
 * Process-wide cache baking all sprite & prop bitmaps once per (dimMode, catStyle)
 * strictly off the main thread. Automatically recreates banks if missing or recycled.
 */
internal object DreamBitmapCache {
    private val cache = ConcurrentHashMap<Pair<Boolean, CatStyle>, DreamBitmapBank>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "DreamSpriteBaker").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
        }
    }

    fun getCached(dimMode: Boolean, catStyle: CatStyle): DreamBitmapBank? {
        val key = dimMode to catStyle
        val existing = cache[key]
        if (existing != null && !existing.isValid()) {
            android.util.Log.w("PixelCat", "DREAM_CACHE_RECYCLED dim=$dimMode style=${catStyle.name}; evicting")
            cache.remove(key, existing)
            return null
        }
        return existing
    }

    fun preloadAsync(
        dimMode: Boolean,
        catStyle: CatStyle,
        onReady: ((DreamBitmapBank) -> Unit)? = null,
    ) {
        val key = dimMode to catStyle
        val existing = getCached(dimMode, catStyle)
        if (existing != null) {
            onReady?.let { cb -> mainHandler.post { cb(existing) } }
            return
        }
        executor.execute {
            val current = getCached(dimMode, catStyle)
            val built = current ?: DreamBitmapBank(dimMode, catStyle).also {
                cache[key] = it
            }
            onReady?.let { cb -> mainHandler.post { cb(built) } }
        }
    }
}

internal class DreamBitmapBank(dimMode: Boolean, catStyle: CatStyle) {
    private val p = dreamPalette(dimMode)
    private val isFemale = catStyle == CatStyle.FEMALE
    private val trackedBitmaps = mutableListOf<Bitmap>()

    private fun bakeTracked(grid: Array<String>, flipX: Boolean = false): ImageBitmap {
        val (bmp, img) = bakeBitmap(grid, p, flipX)
        trackedBitmaps.add(bmp)
        return img
    }

    fun isValid(): Boolean = trackedBitmaps.all { !it.isRecycled }

    private fun resolveGrid(entry: SpriteWithBow): Array<String> =
        if (isFemale) applyCollarStrap(entry.grid, entry.bowCol, entry.bowRow) else entry.grid

    private fun bakeList(
        frames: List<SpriteWithBow>,
        withFlip: Boolean = false,
    ): Pair<List<ImageBitmap>, List<ImageBitmap>> {
        val normal = frames.map { bakeTracked(resolveGrid(it), flipX = false) }
        val flipped = if (withFlip) frames.map { bakeTracked(resolveGrid(it), flipX = true) } else emptyList()
        return normal to flipped
    }

    val walkRight: List<ImageBitmap>
    val walkLeft: List<ImageBitmap>
    val batRight: List<ImageBitmap>
    val batLeft: List<ImageBitmap>
    val pounceRight: List<ImageBitmap>
    val pounceLeft: List<ImageBitmap>
    val rollRight: List<ImageBitmap>
    val rollLeft: List<ImageBitmap>
    val fishWatch: List<ImageBitmap>
    val pawDip: List<ImageBitmap>
    val boxFrames: List<ImageBitmap?>
    val stretch: List<ImageBitmap>
    val lickPaw: List<ImageBitmap>
    val sleep: List<ImageBitmap>

    // Calm vibe-with-music frames.
    val vibeIdle: ImageBitmap
    val vibeBlink: ImageBitmap
    val vibeNod: ImageBitmap
    val vibeTail: ImageBitmap
    val vibePawTap: ImageBitmap

    // Pixelated props at exact same scale.
    val ball: ImageBitmap = bakeTracked(BALL_SPRITE)
    val fishBowlBg: ImageBitmap = bakeTracked(FISH_BOWL_BG)
    val bowlFrontRim: ImageBitmap = bakeTracked(FISH_BOWL_FRONT_RIM)
    val fishRight: List<ImageBitmap> = listOf(bakeTracked(FISH_RIGHT_0), bakeTracked(FISH_RIGHT_1))
    val fishLeft: List<ImageBitmap> = listOf(bakeTracked(FISH_LEFT_0), bakeTracked(FISH_LEFT_1))
    val splashFrames: List<ImageBitmap> = SPLASH_FRAMES.map { bakeTracked(it) }
    val boxFront: ImageBitmap = bakeTracked(BOX_FRONT)
    val cushionFrames: List<ImageBitmap> = CUSHION_FRAMES.map { bakeTracked(it) }
    val pixelZ: ImageBitmap = bakeTracked(PIXEL_Z)

    init {
        val walkPair = bakeList(WALK_ACTION_FRAMES, withFlip = true)
        walkRight = walkPair.first
        walkLeft = walkPair.second

        val batPair = bakeList(BAT_ACTION_FRAMES, withFlip = true)
        batRight = batPair.first
        batLeft = batPair.second

        val pouncePair = bakeList(POUNCE_ACTION_FRAMES, withFlip = true)
        pounceRight = pouncePair.first
        pounceLeft = pouncePair.second

        val rollPair = bakeList(ROLL_ACTION_FRAMES, withFlip = true)
        rollRight = rollPair.first
        rollLeft = rollPair.second

        fishWatch = FISH_WATCH_ACTION_FRAMES.map { bakeTracked(resolveGrid(it)) }
        pawDip = PAW_DIP_ACTION_FRAMES.map { bakeTracked(resolveGrid(it)) }
        boxFrames = BOX_ACTION_FRAMES.map { entry -> entry?.let { bakeTracked(resolveGrid(it)) } }
        stretch = STRETCH_ACTION_FRAMES.map { bakeTracked(resolveGrid(it)) }
        lickPaw = LICK_PAW_ACTION_FRAMES.map { bakeTracked(resolveGrid(it)) }
        sleep = SLEEP_ACTION_FRAMES.map { bakeTracked(resolveGrid(it)) }

        vibeIdle = bakeTracked(resolveGrid(SpriteWithBow(SIT_WATCH_IDLE, 21, 13)))
        vibeBlink = bakeTracked(resolveGrid(SpriteWithBow(SIT_BLINK, 21, 13)))
        vibeNod = bakeTracked(resolveGrid(SpriteWithBow(VIBE_NOD_GRID, 21, 14)))
        vibeTail = bakeTracked(resolveGrid(SpriteWithBow(VIBE_TAIL_GRID, 21, 13)))
        vibePawTap = bakeTracked(resolveGrid(SpriteWithBow(VIBE_PAW_TAP_GRID, 21, 13)))
    }
}

// ---------------------------------------------------------------------------
// Base 32x24 Cat Sprite Keyframes (facing RIGHT; mirrored cleanly in cache)
// ---------------------------------------------------------------------------

private val SIT_WATCH_IDLE: Array<String> = arrayOf(
    "................................",
    "................................",
    "................................",
    "................................",
    "................WW......WW......",
    "...............WGWW....WWGW.....",
    "...............WWWWWWWWWWWW.....",
    "..............WWWWWWWWWWWWWW....",
    "....GG........WWWWWWWWWWWWWW....",
    "...GWWG.......WWEWWWWWWWWEWW....",
    "...WWG........WWEWWWWWWWWEWW....",
    "...WW.........WWWWWWEEWWWWWW....",
    "...WW.........WWWWWWWWWWWWWW....",
    "....WW........GGGGWWWWWWGGGG....",
    "....WWG......WWWWWWWWWWWWWW.....",
    ".....WWW....WWWWWWWWWWWWWWW.....",
    "......WWW...WWWWWWWWWWWWWW......",
    ".......WWWWWWWWWWGGWWWWWWW......",
    "........WWWWWWWWGGGGWWWWWW......",
    ".........WWWWWWWGGGGWWWWW.......",
    "..........WWWWWWGGGGWWWW........",
    "..........WWWW..WWWW.WWW........",
    "..........WWW...WWWW.WWW........",
    "................................",
)

private val SIT_WATCH_RIGHT: Array<String> = arrayOf(
    "................................",
    "................................",
    "................................",
    "................................",
    "................WW......WW......",
    "...............WGWW....WWGW.....",
    "...............WWWWWWWWWWWW.....",
    "..............WWWWWWWWWWWWWW....",
    ".....GG.......WWWWWWWWWWWWWW....",
    "....GWWG......WWWEWWWWWWWWWE....",
    "....WWG.......WWWEWWWWWWWWWE....",
    "....WW........WWWWWWWEEWWWWW....",
    "....WW........WWWWWWWWWWWWWW....",
    "....WW........GGGGWWWWWWGGGG....",
    "....WWG......WWWWWWWWWWWWWW.....",
    ".....WWW....WWWWWWWWWWWWWWW.....",
    "......WWW...WWWWWWWWWWWWWW......",
    ".......WWWWWWWWWWGGWWWWWWW......",
    "........WWWWWWWWGGGGWWWWWW......",
    ".........WWWWWWWGGGGWWWWW.......",
    "..........WWWWWWGGGGWWWW........",
    "..........WWWW..WWWW.WWW........",
    "..........WWW...WWWW.WWW........",
    "................................",
)

private val SIT_WATCH_LEFT: Array<String> = arrayOf(
    "................................",
    "................................",
    "................................",
    "................................",
    "................WW......WW......",
    "...............WGWW....WWGW.....",
    "...............WWWWWWWWWWWW.....",
    "..............WWWWWWWWWWWWWW....",
    "...GG.........WWWWWWWWWWWWWW....",
    "..GWWG........WEWWWWWWWWEWWW....",
    "..WWG.........WEWWWWWWWWEWWW....",
    "...WW.........WWWWWEEWWWWWWW....",
    "...WW.........WWWWWWWWWWWWWW....",
    "....WW........GGGGWWWWWWGGGG....",
    "....WWG......WWWWWWWWWWWWWW.....",
    ".....WWW....WWWWWWWWWWWWWWW.....",
    "......WWW...WWWWWWWWWWWWWW......",
    ".......WWWWWWWWWWGGWWWWWWW......",
    "........WWWWWWWWGGGGWWWWWW......",
    ".........WWWWWWWGGGGWWWWW.......",
    "..........WWWWWWGGGGWWWW........",
    "..........WWWW..WWWW.WWW........",
    "..........WWW...WWWW.WWW........",
    "................................",
)

private val SIT_BLINK: Array<String> = arrayOf(
    "................................",
    "................................",
    "................................",
    "................................",
    "................WW......WW......",
    "...............WGWW....WWGW.....",
    "...............WWWWWWWWWWWW.....",
    "..............WWWWWWWWWWWWWW....",
    "....GG........WWWWWWWWWWWWWW....",
    "...GWWG.......WWWWWWWWWWWWWW....",
    "...WWG........WEEEWWWWWEEEWW....",
    "...WW.........WWWWWWEEWWWWWW....",
    "...WW.........WWWWWWWWWWWWWW....",
    "....WW........GGGGWWWWWWGGGG....",
    "....WWG......WWWWWWWWWWWWWW.....",
    ".....WWW....WWWWWWWWWWWWWWW.....",
    "......WWW...WWWWWWWWWWWWWW......",
    ".......WWWWWWWWWWGGWWWWWWW......",
    "........WWWWWWWWGGGGWWWWWW......",
    ".........WWWWWWWGGGGWWWWW.......",
    "..........WWWWWWGGGGWWWW........",
    "..........WWWW..WWWW.WWW........",
    "..........WWW...WWWW.WWW........",
    "................................",
)

private val WALK_BASE_0: Array<String> = arrayOf(
    "................................",
    "................................",
    "................................",
    "................................",
    "..................WW......WW....",
    ".................WGWW....WWGW...",
    "...GG............WWWWWWWWWWWW...",
    "..GWWG..........WWWWWWWWWWWWWW..",
    "..WWG...........WWWWWWWWWWWWWW..",
    "..WW............WWEWWWWWWWWEWW..",
    "...WW...........WWEWWWWWWWWEWW..",
    "...WW...........WWWWWWEEWWWWWW..",
    "....WW..........WWWWWWWWWWWWWW..",
    "....WWWWWWWWWWWWWWWWWWWWWWWWWW..",
    ".....WWWWWWWWWWWWWWWWWWWWWWW....",
    "......WWWWWWWWWWGGWWWWWWWWW.....",
    "......WWWWWWWWWGGGGWWWWWWWW.....",
    ".......WWWWWWWWWGGWWWWWWWW......",
    ".......WWW..WW......WW..WWW.....",
    "......WWW...WW......WW...WWW....",
    "......WW....WW.......WW...WW....",
    ".....WWW...WWW.......WW..WWW....",
    ".....WWW...WWW.......WW..WWW....",
    "................................",
)

private val WALK_BASE_1: Array<String> = arrayOf(
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "..................WW......WW....",
    ".................WGWW....WWGW...",
    "....GG...........WWWWWWWWWWWW...",
    "...GWWG.........WWWWWWWWWWWWWW..",
    "...WWG..........WWWWWWWWWWWWWW..",
    "...WW...........WWEWWWWWWWWEWW..",
    "...WW...........WWEWWWWWWWWEWW..",
    "....WW..........WWWWWWEEWWWWWW..",
    "....WWWWWWWWWWWWWWWWWWWWWWWWWW..",
    ".....WWWWWWWWWWWWWWWWWWWWWWW....",
    "......WWWWWWWWWWGGWWWWWWWWW.....",
    "......WWWWWWWWWGGGGWWWWWWWW.....",
    ".......WWWWWWWWWGGWWWWWWWW......",
    "........WWW.WWW....WWW.WWW......",
    "........WWW..WW....WW..WWW......",
    ".........WW..WW....WW..WW.......",
    ".........WWW.WWW..WWW.WWW.......",
    ".........WWW.WWW..WWW.WWW.......",
    "................................",
)

private val WALK_BASE_2: Array<String> = arrayOf(
    "................................",
    "................................",
    "................................",
    "................................",
    "..................WW......WW....",
    ".................WGWW....WWGW...",
    "..GG.............WWWWWWWWWWWW...",
    ".GWWG...........WWWWWWWWWWWWWW..",
    "..WWG...........WWWWWWWWWWWWWW..",
    "..WW............WWEWWWWWWWWEWW..",
    "...WW...........WWEWWWWWWWWEWW..",
    "...WW...........WWWWWWEEWWWWWW..",
    "....WW..........WWWWWWWWWWWWWW..",
    "....WWWWWWWWWWWWWWWWWWWWWWWWWW..",
    ".....WWWWWWWWWWWWWWWWWWWWWWW....",
    "......WWWWWWWWWWGGWWWWWWWWW.....",
    "......WWWWWWWWWGGGGWWWWWWWW.....",
    ".......WWWWWWWWWGGWWWWWWWW......",
    "........WW..WWW....WWW..WW......",
    "........WW...WWW..WWW...WW......",
    ".......WW....WW....WW....WW.....",
    ".......WWW...WWW..WWW...WWW.....",
    ".......WWW...WWW..WWW...WWW.....",
    "................................",
)

private val WALK_BASE_3: Array<String> = arrayOf(
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "..................WW......WW....",
    ".................WGWW....WWGW...",
    "...GG............WWWWWWWWWWWW...",
    "..GWWG..........WWWWWWWWWWWWWW..",
    "...WWG..........WWWWWWWWWWWWWW..",
    "...WW...........WWEWWWWWWWWEWW..",
    "...WW...........WWEWWWWWWWWEWW..",
    "....WW..........WWWWWWEEWWWWWW..",
    "....WWWWWWWWWWWWWWWWWWWWWWWWWW..",
    ".....WWWWWWWWWWWWWWWWWWWWWWW....",
    "......WWWWWWWWWWGGWWWWWWWWW.....",
    "......WWWWWWWWWGGGGWWWWWWWW.....",
    ".......WWWWWWWWWGGWWWWWWWW......",
    ".......WWWW.WWW....WWW.WWWW.....",
    ".......WW...WW......WW...WW.....",
    ".......WW...WW......WW...WW.....",
    ".......WWW..WWW....WWW..WWW.....",
    ".......WWW..WWW....WWW..WWW.....",
    "................................",
)

private val BAT_UP: Array<String> = arrayOf(
    "................................",
    "................................",
    "................................",
    "................................",
    "................WW......WW......",
    "...............WGWW....WWGW.....",
    "...............WWWWWWWWWWWW.....",
    "..............WWWWWWWWWWWWWW....",
    "....GG........WWWWWWWWWWWWWW....",
    "...GWWG.......WWEWWWWWWWWEWW....",
    "...WWG........WWEWWWWWWWWEWW....",
    "...WW.........WWWWWWEEWWWWWW....",
    "...WW.........WWWWWWWWWWWWWW....",
    "....WW........GGGGWWWWWWGGGG....",
    "....WWG......WWWWWWWWWWWWWW.WW..",
    ".....WWW....WWWWWWWWWWWWWWWWWWW.",
    "......WWW...WWWWWWWWWWWWWWWWWWW.",
    ".......WWWWWWWWWWGGWWWWWWWWW.WW.",
    "........WWWWWWWWGGGGWWWWWW......",
    ".........WWWWWWWGGGGWWWWW.......",
    "..........WWWWWWGGGGWWWW........",
    "..........WWWW..WWWW............",
    "..........WWW...WWWW............",
    "................................",
)

private val BAT_SWAT: Array<String> = arrayOf(
    "................................",
    "................................",
    "................................",
    "................................",
    "................WW......WW......",
    "...............WGWW....WWGW.....",
    "...............WWWWWWWWWWWW.....",
    "..............WWWWWWWWWWWWWW....",
    "....GG........WWWWWWWWWWWWWW....",
    "...GWWG.......WWEWWWWWWWWEWW....",
    "...WWG........WWEWWWWWWWWEWW....",
    "...WW.........WWWWWWEEWWWWWW....",
    "...WW.........WWWWWWWWWWWWWW....",
    "....WW........GGGGWWWWWWGGGG....",
    "....WWG......WWWWWWWWWWWWWW.....",
    ".....WWW....WWWWWWWWWWWWWWW.....",
    "......WWW...WWWWWWWWWWWWWW......",
    ".......WWWWWWWWWWGGWWWWWWW......",
    "........WWWWWWWWGGGGWWWWWW..WW..",
    ".........WWWWWWWGGGGWWWWWWWWWWW.",
    "..........WWWWWWGGGGWWWWWWWWWWW.",
    "..........WWWW..WWWW.........WW.",
    "..........WWW...WWWW............",
    "................................",
)

private val CROUCH_BASE: Array<String> = arrayOf(
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "..................WW......WW....",
    ".................WGWW....WWGW...",
    "...GG............WWWWWWWWWWWW...",
    "..GWWG..........WWWWWWWWWWWWWW..",
    "...WWG..........WWWWWWWWWWWWWW..",
    "...WW...........WWEWWWWWWWWEWW..",
    "...WWW..........WWEWWWWWWWWEWW..",
    "....WWWWWWWWWWWWWWWWWWEEWWWWWW..",
    ".....WWWWWWWWWWWWWWWWWWWWWWWWW..",
    ".....WWWWWWWWWWGGGGWWWWWWWWW....",
    "......WWWWWWWWGGGGGGWWWWWWWW....",
    "......WWWWWWWWWGGGGWWWWWWWW.....",
    "......WWWW..WWW....WWW..WWWW....",
    ".....WWWW...WWW....WWW...WWWW...",
    ".....WWWW...WWW....WWW...WWWW...",
    "................................",
)

private val POUNCE_BASE: Array<String> = arrayOf(
    "................................",
    "................................",
    "................................",
    "................................",
    "...................WW......WW...",
    "..GG..............WGWW....WWGW..",
    ".GWWG.............WWWWWWWWWWWW..",
    "..WWG............WWWWWWWWWWWWWW.",
    "...WW............WWWWWWWWWWWWWW.",
    "...WWW...........WWEWWWWWWWWEWW.",
    "....WWWW.........WWEWWWWWWWWEWW.",
    ".....WWWWWWWWWWWWWWWWWWEEWWWWWW.",
    "......WWWWWWWWWWWWWWWWWWWWWWWW..",
    ".......WWWWWWWWWWGGWWWWWWWWW....",
    ".......WWWWWWWWWGGGGWWWWWWWWW...",
    "......WWWW..WWWWGGGGWWW..WWWWW..",
    ".....WWWW...WWW......WWW..WWWW..",
    "....WWWW....WW........WW...WWW..",
    "....WWW.....................WW..",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
)

private val ROLL_BASE_0: Array<String> = arrayOf(
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "..........WW...WW...............",
    "..........WW...WW...WW....WW....",
    "..........WW...WW..WGWW..WWGW...",
    "..........WW..WW...WWWWWWWWWW...",
    "..GG......WWWWWW..WWWWWWWWWWWW..",
    ".GWWG....WWWWWWW..WWWWWWWWWWWW..",
    "..WWG...WWWWGGGG..WEEEWWWWEEEW..",
    "...WW..WWWWGGGGGGWWWWWWWWWWWW...",
    "...WW..WWWWGGGGGGWWWWWWEEWWWW...",
    "...WWW.WWWWGGGGWWWWWWWWWWWWWW...",
    "....WWWWWWWWWWWWWWWWWWWWWWWW....",
    ".....WWWWWWWWWWWWWWWWWWWWWW.....",
    ".......WWWWWWWWWWWWWWWWWW.......",
    "................................",
)

private val ROLL_BASE_1: Array<String> = arrayOf(
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    ".........WW...WW................",
    ".........WW...WW....WW....WW....",
    ".........WW...WW...WGWW..WWGW...",
    ".........WW...WW...WWWWWWWWWW...",
    "...GG....WWWWWW...WWWWWWWWWWWW..",
    "..GWWG..WWWWWWW...WWWWWWWWWWWW..",
    "...WWG..WWWWGGGG..WWEWWWWWWWEW..",
    "....WW.WWWWGGGGGGWWWWWWWWWWWW...",
    "....WW.WWWWGGGGGGWWWWWWEEWWWW...",
    "....WWWWWWWGGGGWWWWWWWWWWWWWW...",
    ".....WWWWWWWWWWWWWWWWWWWWWWW....",
    "......WWWWWWWWWWWWWWWWWWWWW.....",
    "........WWWWWWWWWWWWWWWWW.......",
    "................................",
)

private val PAW_DIP_REACH: Array<String> = arrayOf(
    "................................",
    "................................",
    "................................",
    "................................",
    "..............WW......WW........",
    ".............WGWW....WWGW.......",
    ".............WWWWWWWWWWWW.......",
    "............WWWWWWWWWWWWWW......",
    "..GG........WWWWWWWWWWWWWW......",
    ".GWWG.......WWWEWWWWWWWWWE......",
    ".WWG........WWWEWWWWWWWWWE......",
    ".WW.........WWWWWWWEEWWWWW..WWW.",
    ".WW.........WWWWWWWWWWWWWW.WWWW.",
    "..WW........WWWWWWWWWWWWWW.WW.WW",
    "..WWG......WWWWWWWWWWWWWWWWWW.GG",
    "...WWW....WWWWWWWWWWWWWWWWWW....",
    "....WWW...WWWWWWWWWWWWWWWW......",
    ".....WWWWWWWWWWGGWWWWWWWW.......",
    "......WWWWWWWWGGGGWWWWWW........",
    ".......WWWWWWWGGGGWWWWW.........",
    "........WWWWWWGGGGWWWW..........",
    "........WWWW..WWWW..............",
    "........WWW...WWWW..............",
    "................................",
)

private val PAW_DIP_DOWN: Array<String> = arrayOf(
    "................................",
    "................................",
    "................................",
    "................................",
    "..............WW......WW........",
    ".............WGWW....WWGW.......",
    ".............WWWWWWWWWWWW.......",
    "............WWWWWWWWWWWWWW......",
    "..GG........WWWWWWWWWWWWWW......",
    ".GWWG.......WWWEWWWWWWWWWE......",
    ".WWG........WWWEWWWWWWWWWE......",
    ".WW.........WWWWWWWEEWWWWW..WWW.",
    ".WW.........WWWWWWWWWWWWWW.WWWWW",
    "..WW........WWWWWWWWWWWWWW.WW.WW",
    "..WWG......WWWWWWWWWWWWWWWWWW.WW",
    "...WWW....WWWWWWWWWWWWWWWWW...WW",
    "....WWW...WWWWWWWWWWWWWWWW....WW",
    ".....WWWWWWWWWWGGWWWWWWWW.....GG",
    "......WWWWWWWWGGGGWWWWWW........",
    ".......WWWWWWWGGGGWWWWW.........",
    "........WWWWWWGGGGWWWW..........",
    "........WWWW..WWWW..............",
    "........WWW...WWWW..............",
    "................................",
)

private val STRETCH_BOW: Array<String> = arrayOf(
    "................................",
    "................................",
    ".......GG.......................",
    "......GWWG......................",
    "......WWG.......................",
    "......WW........................",
    "......WW........................",
    "......WWW.......................",
    ".....WWWWW......................",
    "....WWWWWWWW....................",
    "...WWWWWWWWW....................",
    "...WWWWWWWWWWW..................",
    "..WWWWWWWWWWWWW...WW......WW....",
    "..WWWWGGWWWWWWWW.WGWW....WWGW...",
    "..WWWGGGGWWWWWWWWWWWWWWWWWWWW...",
    "..WWWGGGGWWWWWWWWWWWWWWWWWWWWW..",
    "...WWWGGWWWWWWWWWWWWWWWWWWWWWW..",
    "...WWW..WWWWWWWWWWWEWWWWWWWEWW..",
    "...WW...WWWWWWWWWWWWWWWEEWWWWW..",
    "...WW....WWWWWWWWWWWWWWWWWWWWW..",
    "...WW.....WWWWWWWWWWWWWWWWWWWWW.",
    "...WWW....WWWWWW....WWWW...WWWW.",
    "...WWW....WWWWWW....WWWW...WWWW.",
    "................................",
)

private val STRETCH_DEEP: Array<String> = arrayOf(
    "................................",
    "........GG......................",
    ".......GWWG.....................",
    ".......WWG......................",
    ".......WW.......................",
    ".......WW.......................",
    "......WWW.......................",
    ".....WWWWW......................",
    "....WWWWWWW.....................",
    "...WWWWWWWWW....................",
    "...WWWWWWWWWW...................",
    "..WWWWWWWWWWWW..................",
    "..WWWWGGWWWWWWW...WW......WW....",
    "..WWWGGGGWWWWWWW.WGWW....WWGW...",
    "..WWWGGGGWWWWWWWWWWWWWWWWWWWW...",
    "..WWWWGGWWWWWWWWWWWWWWWWWWWWWW..",
    "...WWW..WWWWWWWWWWWWWWWWWWWWWW..",
    "...WW...WWWWWWWWWWEEEWWWWEEEWW..",
    "...WW...WWWWWWWWWWWWWWEEWWWWWW..",
    "...WW....WWWWWWWWWWWWWWWWWWWWW..",
    "...WW.....WWWWWWWWWWWWWWWWWWWWW.",
    "...WWW....WWWWWW....WWWW...WWWW.",
    "...WWW....WWWWWW....WWWW...WWWW.",
    "................................",
)

private val STRETCH_YAWN: Array<String> = arrayOf(
    "................................",
    "................................",
    "................................",
    "................................",
    "................WW......WW......",
    "...............WGWW....WWGW.....",
    "...............WWWWWWWWWWWW.....",
    "..............WWWWWWWWWWWWWW....",
    "....GG........WWWWWWWWWWWWWW....",
    "...GWWG.......WEEEWWWWWEEEWW....",
    "...WWG........WWWWWWWWWWWWWW....",
    "...WW.........WWWWWEEEEWWWWW....",
    "...WW.........WWWWWEGGEWWWWW....",
    "....WW........GGGGWWWWWWGGGG....",
    "....WWG......WWWWWWWWWWWWWW.....",
    ".....WWW....WWWWWWWWWWWWWWW.....",
    "......WWW...WWWWWWWWWWWWWW......",
    ".......WWWWWWWWWWGGWWWWWWW......",
    "........WWWWWWWWGGGGWWWWWW......",
    ".........WWWWWWWGGGGWWWWW.......",
    "..........WWWWWWGGGGWWWW........",
    "..........WWWW..WWWW.WWW........",
    "..........WWW...WWWW.WWW........",
    "................................",
)

private val LICK_LIFT: Array<String> = arrayOf(
    "................................",
    "................................",
    "................................",
    "................................",
    "................WW......WW......",
    "...............WGWW....WWGW.....",
    "...............WWWWWWWWWWWW.....",
    "..............WWWWWWWWWWWWWW....",
    "....GG........WWWWWWWWWWWWWW....",
    "...GWWG.......WWEWWWWWWWWEWW....",
    "...WWG........WWEWWWWWWWWEWW....",
    "...WW.........WWWWWWEEWWWWWW....",
    "...WW.........WWWWWWWWWWWWWW.GG.",
    "....WW........WWWWWWWWWWWWWW.WW.",
    "....WWG......WWWWWWWWWWWWWW..WW.",
    ".....WWW....WWWWWWWWWWWWWW.WWWW.",
    "......WWW...WWWWWWWWWWWWWW.WWW..",
    ".......WWWWWWWWWWGGWWWWWWWWWW...",
    "........WWWWWWWWGGGGWWWWWW......",
    ".........WWWWWWWGGGGWWWWW.......",
    "..........WWWWWWGGGGWWWW........",
    "..........WWWW..WWWW............",
    "..........WWW...WWWW............",
    "................................",
)

private val LICK_TONGUE: Array<String> = arrayOf(
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................WW......WW......",
    "...............WGWW....WWGW.....",
    "...............WWWWWWWWWWWW.....",
    "....GG........WWWWWWWWWWWWWW....",
    "...GWWG.......WWWWWWWWWWWWWW....",
    "...WWG........WEEEWWWWWEEEWW....",
    "...WW.........WWWWWWEEWWWWWW....",
    "...WW.........WWWWWWWEEWW.GG....",
    "....WW........WWWWWWWWWWSSWW....",
    "....WWG......WWWWWWWWWWWW.WW....",
    ".....WWW....WWWWWWWWWWWW.WWW....",
    "......WWW...WWWWWWWWWWWW.WW.....",
    ".......WWWWWWWWWWGGWWWWWWWW.....",
    "........WWWWWWWWGGGGWWWWWW......",
    ".........WWWWWWWGGGGWWWWW.......",
    "..........WWWWWWGGGGWWWW........",
    "..........WWWW..WWWW............",
    "..........WWW...WWWW............",
    "................................",
)

private val LICK_WASH: Array<String> = arrayOf(
    "................................",
    "................................",
    "................................",
    "................................",
    "................WW......WW......",
    "...............WGWW....WWGW.....",
    "...............WWWWWWWWWWWW.....",
    "..............WWWWWWWWWWWWWW.GG.",
    "....GG........WWWWWWWWWWWWWW.WW.",
    "...GWWG.......WEEEWWWWWEEEWW.WW.",
    "...WWG........WWWWWWWWWWWWWW.WW.",
    "...WW.........WWWWWWEEWWWWWW.WW.",
    "...WW.........WWWWWWWWWWWWWW.WW.",
    "....WW........WWWWWWWWWWWWWW.WW.",
    "....WWG......WWWWWWWWWWWWWW..WW.",
    ".....WWW....WWWWWWWWWWWWWWWWWW..",
    "......WWW...WWWWWWWWWWWWWWWW....",
    ".......WWWWWWWWWWGGWWWWWWW......",
    "........WWWWWWWWGGGGWWWWWW......",
    ".........WWWWWWWGGGGWWWWW.......",
    "..........WWWWWWGGGGWWWW........",
    "..........WWWW..WWWW............",
    "..........WWW...WWWW............",
    "................................",
)

private val SLEEP_REST: Array<String> = arrayOf(
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "..................WW.....WW.....",
    ".................WGWW...WWGW....",
    "........GGGGGG...WWWWWWWWWWW....",
    "......GGGGWWWWWWWWWWWWWWWWWWW...",
    ".....GGGWWWWWWWWWWWWWWWWWWWWW...",
    "....GGWWWWWWWWWWWEEEWWWWEEEWW...",
    "....GWWWWWWWWWWWWWWWWEEWWWWWW...",
    "....WWWWWWWWWWWWWWWWWWWWWWWWW...",
    ".....WWWWWWGGWWWWWWWWWWWWWWW....",
    "......WWWWWGGGGGGGGWWWWWWWW.....",
    ".......WWWWGGGGGGGGGGGGWWW......",
    "................................",
)

private val SLEEP_INHALE: Array<String> = arrayOf(
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "........GGGGGG..................",
    "......GGGGWWWWWW..WW.....WW.....",
    ".....GGGWWWWWWWWW.WGWW...WWGW...",
    "....GGWWWWWWWWWWWWWWWWWWWWWWW...",
    "....GWWWWWWWWWWWWWWWWWWWWWWWW...",
    "....WWWWWWWWWWWWWEEEWWWWEEEWW...",
    "....WWWWWWWWWWWWWWWWWEEWWWWWW...",
    "....WWWWWWWWWWWWWWWWWWWWWWWWW...",
    ".....WWWWWWWWWWWWWWWWWWWWWWWW...",
    ".....WWWWWWGGWWWWWWWWWWWWWWW....",
    "......WWWWWGGGGGGGGWWWWWWWW.....",
    ".......WWWWGGGGGGGGGGGGWWW......",
    "................................",
)

private val BOX_EARS_LOW: Array<String> = arrayOf(
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "...........WW........WW.........",
    "..........WGWW......WWGW........",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
)

private val BOX_EARS_FULL: Array<String> = arrayOf(
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "...........WW........WW.........",
    "..........WGWW......WWGW........",
    "..........WWWW......WWWW........",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
)

private val BOX_PEEK: Array<String> = arrayOf(
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "..........WW........WW..........",
    ".........WGWW......WWGW.........",
    ".........WWWWWWWWWWWWWW.........",
    "........WWWWWWWWWWWWWWWW........",
    "........WWWEWWWWWWWWWEWW........",
    "........WWWEWWWWWWWWWEWW........",
    "........WWWWWWWWWWWWWWWW........",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
)

private val BOX_POPOUT: Array<String> = arrayOf(
    "................................",
    "................................",
    "................................",
    "................................",
    "..........WW........WW..........",
    ".........WGWW......WWGW.........",
    ".........WWWWWWWWWWWWWW.........",
    "........WWWWWWWWWWWWWWWW........",
    "........WWWWWWWWWWWWWWWW........",
    "........WWEWWWWWWWWWEWWW........",
    "........WWEWWWWWWWWWEWWW........",
    "........WWWWWWEEWWWWWWWW........",
    "........WWWWWWWWWWWWWWWW........",
    "........WWGGGGWWWWGGWWWW........",
    "........WWWWW......WWWWW........",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
)

// ---------------------------------------------------------------------------
// Crisp integer-pixel follow-through transform helper (tail & ear lag)
// ---------------------------------------------------------------------------

private fun shiftSubRegion(
    grid: Array<String>,
    rowRange: IntRange,
    colRange: IntRange,
    dx: Int = 0,
    dy: Int = 0,
): Array<String> {
    if (dx == 0 && dy == 0) return grid
    val h = grid.size
    val w = grid[0].length
    val buf = Array(h) { r -> grid[r].toCharArray() }
    val extracted = mutableListOf<Triple<Int, Int, Char>>()

    for (r in rowRange) {
        if (r !in 0 until h) continue
        for (c in colRange) {
            if (c !in 0 until w) continue
            val ch = buf[r][c]
            if (ch != '.') {
                extracted.add(Triple(r, c, ch))
                buf[r][c] = '.'
            }
        }
    }
    for ((r, c, ch) in extracted) {
        val nr = r + dy
        val nc = c + dx
        if (nr in 0 until h && nc in 0 until w) {
            buf[nr][nc] = ch
        }
    }
    return Array(h) { r -> String(buf[r]) }
}

private fun shiftWhole(grid: Array<String>, dy: Int): Array<String> =
    shiftSubRegion(grid, 0 until grid.size, 0 until grid[0].length, dx = 0, dy = dy)

// Subtle calm beat-vibe poses (small 1px moves only, no shaking).
private val VIBE_NOD_GRID: Array<String> =
    shiftSubRegion(SIT_WATCH_IDLE, 4..12, 13..28, dx = 0, dy = 1)
private val VIBE_TAIL_GRID: Array<String> =
    shiftSubRegion(SIT_WATCH_IDLE, 7..16, 0..8, dx = 1, dy = 0)
private val VIBE_PAW_TAP_GRID: Array<String> = arrayOf(
    "................................",
    "................................",
    "................................",
    "................................",
    "................WW......WW......",
    "...............WGWW....WWGW.....",
    "...............WWWWWWWWWWWW.....",
    "..............WWWWWWWWWWWWWW....",
    "....GG........WWWWWWWWWWWWWW....",
    "...GWWG.......WWEWWWWWWWWEWW....",
    "...WWG........WWEWWWWWWWWEWW....",
    "...WW.........WWWWWWEEWWWWWW....",
    "...WW.........WWWWWWWWWWWWWW....",
    "....WW........GGGGWWWWWWGGGG....",
    "....WWG......WWWWWWWWWWWWWW.....",
    ".....WWW....WWWWWWWWWWWWWWW.....",
    "......WWW...WWWWWWWWWWWWWW......",
    ".......WWWWWWWWWWGGWWWWWWW......",
    "........WWWWWWWWGGGGWWWWWW......",
    ".........WWWWWWWGGGGWWWWW.......",
    "..........WWWWWWGGGGWWWW..WW....",
    "..........WWWW..WWWW.WWW.WWW....",
    "..........WWW...WWWW.WWW........",
    "................................",
)

// ---------------------------------------------------------------------------
// Smooth 8-9 frame calmer action lists with hold poses, blinks, tail sway & bow tie anchor
// ---------------------------------------------------------------------------

private fun sw(grid: Array<String>, bowCol: Int?, bowRow: Int?) = SpriteWithBow(grid, bowCol, bowRow)

private val WALK_ACTION_FRAMES: List<SpriteWithBow> = listOf(
    sw(WALK_BASE_0, 23, 13),
    sw(shiftSubRegion(WALK_BASE_1, 4..12, 0..7, dx = -1, dy = 0), 23, 14),
    sw(WALK_BASE_1, 23, 14),
    sw(shiftSubRegion(WALK_BASE_1, 4..6, 15..29, dx = 0, dy = -1), 23, 14),
    sw(WALK_BASE_2, 23, 13),
    sw(shiftSubRegion(WALK_BASE_3, 4..12, 0..7, dx = 1, dy = 0), 23, 14),
    sw(WALK_BASE_3, 23, 14),
    sw(shiftSubRegion(WALK_BASE_3, 4..6, 15..29, dx = 0, dy = -1), 23, 14),
)

private val BAT_ACTION_FRAMES: List<SpriteWithBow> = listOf(
    sw(SIT_WATCH_IDLE, 21, 13),
    sw(SIT_WATCH_IDLE, 21, 13),                                                // Calm hold
    sw(shiftSubRegion(SIT_WATCH_RIGHT, 7..16, 0..8, dx = -1, dy = 0), 21, 13),
    sw(shiftSubRegion(BAT_UP, 4..6, 14..27, dx = 0, dy = -1), 21, 13),
    sw(BAT_UP, 21, 13),
    sw(BAT_SWAT, 21, 13),
    sw(shiftSubRegion(BAT_SWAT, 7..16, 0..8, dx = 1, dy = -1), 21, 13),
    sw(SIT_BLINK, 21, 13),
)

private val POUNCE_ACTION_FRAMES: List<SpriteWithBow> = listOf(
    sw(CROUCH_BASE, 23, 16),
    sw(CROUCH_BASE, 23, 16),                                                   // Anticipation hold
    sw(shiftSubRegion(CROUCH_BASE, 7..9, 16..29, dx = 0, dy = 1), 23, 16),
    sw(shiftSubRegion(POUNCE_BASE, 4..10, 0..7, dx = -1, dy = 1), 24, 12),
    sw(POUNCE_BASE, 24, 12),
    sw(shiftSubRegion(POUNCE_BASE, 4..6, 17..30, dx = 0, dy = -1), 24, 12),
    sw(shiftSubRegion(CROUCH_BASE, 7..16, 0..8, dx = 1, dy = -1), 23, 16),
    sw(SIT_WATCH_IDLE, 21, 13),
)

private val ROLL_ACTION_FRAMES: List<SpriteWithBow> = listOf(
    sw(shiftSubRegion(ROLL_BASE_0, 10..13, 9..16, dx = -1, dy = 0), 20, 19),
    sw(ROLL_BASE_0, 20, 19),
    sw(ROLL_BASE_0, 20, 19),                                                   // Happy purr hold
    sw(shiftSubRegion(ROLL_BASE_0, 14..18, 0..7, dx = 0, dy = -1), 20, 19),
    sw(ROLL_BASE_1, 20, 19),
    sw(ROLL_BASE_1, 20, 19),
    sw(shiftSubRegion(ROLL_BASE_1, 10..13, 8..16, dx = 1, dy = 0), 20, 19),
    sw(shiftSubRegion(ROLL_BASE_1, 14..18, 0..7, dx = 1, dy = -1), 20, 19),
)

private val FISH_WATCH_ACTION_FRAMES: List<SpriteWithBow> = listOf(
    sw(SIT_WATCH_IDLE, 21, 13),
    sw(SIT_WATCH_IDLE, 21, 13),                                                // Hold
    sw(SIT_WATCH_RIGHT, 21, 13),
    sw(shiftSubRegion(SIT_WATCH_RIGHT, 4..6, 14..27, dx = 0, dy = -1), 21, 13),
    sw(SIT_WATCH_RIGHT, 21, 13),                                               // Watch hold
    sw(SIT_WATCH_LEFT, 21, 13),
    sw(shiftSubRegion(SIT_WATCH_IDLE, 7..16, 0..8, dx = 1, dy = 0), 21, 13),
    sw(SIT_BLINK, 21, 13),
)

private val PAW_DIP_ACTION_FRAMES: List<SpriteWithBow> = listOf(
    sw(SIT_WATCH_RIGHT, 21, 13),
    sw(shiftSubRegion(PAW_DIP_REACH, 4..6, 15..29, dx = 0, dy = -1), 19, 13),
    sw(PAW_DIP_REACH, 19, 13),
    sw(PAW_DIP_REACH, 19, 13),                                                 // Hold above water
    sw(PAW_DIP_DOWN, 19, 13),
    sw(shiftSubRegion(PAW_DIP_DOWN, 7..16, 0..8, dx = 1, dy = -1), 19, 13),
    sw(SIT_BLINK, 21, 13),
    sw(SIT_WATCH_IDLE, 21, 13),
)

private val BOX_ACTION_FRAMES: List<SpriteWithBow?> = listOf(
    null,
    sw(BOX_EARS_LOW, null, null),
    sw(BOX_EARS_FULL, null, null),
    sw(BOX_PEEK, null, null),
    sw(BOX_PEEK, null, null),                                                  // Curious hold
    null,
    sw(shiftWhole(BOX_POPOUT, dy = -1), 16, 11),
    sw(BOX_POPOUT, 16, 12),
    sw(BOX_POPOUT, 16, 12),                                                    // Happy pop hold
)

private val STRETCH_ACTION_FRAMES: List<SpriteWithBow> = listOf(
    sw(SIT_WATCH_IDLE, 21, 13),
    sw(shiftSubRegion(STRETCH_BOW, 2..8, 4..10, dx = -1, dy = 1), 23, 19),
    sw(STRETCH_BOW, 23, 19),
    sw(STRETCH_DEEP, 23, 19),
    sw(STRETCH_DEEP, 23, 19),                                                  // Deep hold
    sw(shiftSubRegion(STRETCH_DEEP, 1..6, 5..10, dx = 1, dy = 0), 23, 19),
    sw(STRETCH_YAWN, 21, 13),
    sw(STRETCH_YAWN, 21, 13),                                                  // Yawn hold
    sw(SIT_BLINK, 21, 13),
)

private val LICK_PAW_ACTION_FRAMES: List<SpriteWithBow> = listOf(
    sw(SIT_WATCH_IDLE, 21, 13),
    sw(LICK_LIFT, 21, 13),
    sw(LICK_LIFT, 21, 13),                                                     // Hold raised paw
    sw(LICK_TONGUE, 21, 14),
    sw(shiftSubRegion(LICK_TONGUE, 5..7, 15..28, dx = 0, dy = 1), 21, 14),
    sw(LICK_TONGUE, 21, 14),
    sw(LICK_WASH, 21, 13),
    sw(SIT_BLINK, 21, 13),
)

private val SLEEP_ACTION_FRAMES: List<SpriteWithBow> = listOf(
    sw(SLEEP_REST, 22, 19),
    sw(SLEEP_REST, 22, 19),                                                    // Calm pause
    sw(shiftSubRegion(SLEEP_REST, 13..18, 4..15, dx = 0, dy = -1), 22, 19),
    sw(SLEEP_INHALE, 22, 18),
    sw(shiftSubRegion(SLEEP_INHALE, 12..14, 17..28, dx = 0, dy = -1), 22, 18),
    sw(SLEEP_INHALE, 22, 18),                                                  // Breath peak hold
    sw(shiftSubRegion(SLEEP_REST, 13..18, 4..15, dx = 0, dy = -1), 22, 19),
    sw(SLEEP_REST, 22, 19),
)

// ---------------------------------------------------------------------------
// Pixelated props (exact same nearest-neighbor pixel scale; orange = fish ONLY)
// ---------------------------------------------------------------------------

private val BALL_SPRITE: Array<String> = arrayOf(
    ".WW.",
    "WWGG",
    "GGGG",
    ".GG.",
)

private val FISH_BOWL_BG: Array<String> = arrayOf(
    "...DDDDDDDDDDDD...",
    "..D............D..",
    ".D..............D.",
    "D................D",
    "D..S.............D",
    "D..S.............D",
    "D................D",
    "D................D",
    "D................D",
    ".D..............D.",
    "..D............D..",
    "...DDDDDDDDDDDD...",
)

private val FISH_BOWL_FRONT_RIM: Array<String> = arrayOf(
    "..................",
    "................SD",
    ".D..S.SSSS.SS.S.D.",
    "D................D",
    "..................",
    "..................",
    "..................",
    "..................",
    "..................",
    "..................",
    "..................",
    "...DDDDDDDDDDDD...",
)

private val FISH_RIGHT_0: Array<String> = arrayOf(
    "F..OO.",
    "FFOOOE",
    "F.OOO.",
    "...O..",
)

private val FISH_RIGHT_1: Array<String> = arrayOf(
    "...OO.",
    "FFOOOE",
    ".FOOO.",
    "...O..",
)

private val FISH_LEFT_0: Array<String> = arrayOf(
    ".OO..F",
    "EOOOFF",
    ".OOO.F",
    "..O...",
)

private val FISH_LEFT_1: Array<String> = arrayOf(
    ".OO...",
    "EOOOFF",
    ".OOOF.",
    "..O...",
)

private val SPLASH_FRAMES: List<Array<String>> = listOf(
    arrayOf(
        ".....",
        "..S..",
        "S...S",
        ".....",
    ),
    arrayOf(
        ".S.S.",
        ".....",
        "..S..",
        ".....",
    ),
    arrayOf(
        "S...S",
        ".....",
        ".....",
        ".....",
    ),
)

private val BOX_FRONT: Array<String> = arrayOf(
    "DDGGGGGGGGGGGGGGGGGGGGDD",
    "DGGGGGGGGGGGGGGGGGGGGGGD",
    ".DGGGGGGGGGGGGGGGGGGGGD.",
    ".DGGGGGGGGGGGGGGGGGGGGD.",
    ".DGGGGGGGGGGGGGGGGGGGGD.",
    ".DGGGGGGGDDDDDDGGGGGGGD.",
    ".DGGGGGGGGGGGGGGGGGGGGD.",
    ".DGGGGGGGGGGGGGGGGGGGGD.",
    ".DGGGGGGGGGGGGGGGGGGGGD.",
    ".DGGGGGGGGGGGGGGGGGGGGD.",
    ".DDDDDDDDDDDDDDDDDDDDDD.",
)

private val CUSHION_FRAMES: List<Array<String>> = listOf(
    arrayOf(
        "..DDGGGGGGGGGGGGGGGGGGGGGGGGGGGGDD..",
        ".DGGWWWWGGGGGGGGGGGGGGGGGGGGWWWWGGD.",
        "DGGGGGGGGGGGGGGGGGGGGGGGGGGGGGGGGGGD",
        "DGGDDDDGGGGGGGGGGGGGGGGGGGGGGDDDDGGD",
        ".DDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDD.",
    ),
    arrayOf(
        "....................................",
        "..DDGGGGGGGGGGGGGGGGGGGGGGGGGGGGDD..",
        "DGGWWWWGGGGGGGGGGGGGGGGGGGGGGWWWWGGD",
        "DGGDDDDGGGGGGGGGGGGGGGGGGGGGGDDDDGGD",
        ".DDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDD.",
    ),
)

private val PIXEL_Z: Array<String> = arrayOf(
    "SSS",
    "..S",
    ".S.",
    "S..",
    "SSS",
)

// ---------------------------------------------------------------------------
// State machine & frame-clock renderer
// ---------------------------------------------------------------------------

private enum class DreamPhase {
    WALKING_TO_SCENE,
    PLAYING_SCENE,
}

private enum class VibeMove {
    IDLE,
    BLINK,
    HEAD_NOD,
    TAIL_SWING,
    PAW_TAP,
}

@Stable
private class DreamCatState {
    var phase: DreamPhase = DreamPhase.PLAYING_SCENE
    var currentScene: DreamCatScene = DreamCatScene.BALL
    var nextScene: DreamCatScene? = null

    var walkStartCol: Float = 14f
    var walkTargetCol: Float = 14f
    var walkProgress: Float = 1f
    var walkDurationSec: Float = 1f

    var catCol: Float = 14f
    var facingLeft: Boolean = false
    var jumpRows: Float = 0f

    var sceneTimeSec: Float = 0f
    var sceneDurationSec: Float = 17f
    var spriteTimeSec: Float = 0f
    var propAlpha: Float = 1f

    var ballCol: Float = 40f
    var ballVelCols: Float = 0f
    var ballSubAction: Int = 0
    var ballSubTimeSec: Float = 0f

    var fishOffsetCol: Float = 4f
    var fishDir: Float = 1f
    var fishDarted: Boolean = false
    var splashSec: Float = 0f

    // Beat vibe state (calm: max 1 small move per beat, smoothed bass or 90 BPM).
    var smoothedBass: Float = 0f
    var baselineBass: Float = 0.28f
    var lastBeatSec: Float = -1f
    var beatCount: Int = 0
    var vibeMove: VibeMove = VibeMove.IDLE
    var vibeHoldSec: Float = 0f
    var vibeBallCol: Float = 44f
    var vibeBallVelCols: Float = 0f
    var pausedBlinkTimerSec: Float = 0f

    var totalElapsedSec: Float = 0f
    var lastSleepEndMs: Float = 0f
    var manualSceneRequest: DreamCatScene? = null

    var lastSignature: Long = Long.MIN_VALUE
    var renderVersion by mutableIntStateOf(0)
}

/**
 * Calm, battery-safe 32x24 cached-bitmap pixel cat for the charging screen saver & preview.
 *
 * - Supports [CatStyle.MALE] (plain) and [CatStyle.FEMALE] (small pink pixel bow tie on neck).
 * - Stays inside a compact center stage (~240dp wide), no crossing the whole screen.
 * - Sprite cadence: 7 fps calm playback with hold pauses, blinks, and tail sway;
 *   soft 15-20s scene transitions.
 * - When [isMusicPlaying] is true: gentle head nod, tail swing, paw tap, and occasional
 *   slow ball roll synced to smoothed Visualizer bass energy (or calm 90 BPM fallback),
 *   strictly max one small move per beat.
 * - When [isMusicPaused] is true: settles calmly and sits with occasional peaceful blinks.
 */
@Composable
fun DreamPixelCat(
    active: Boolean = true,
    dimMode: Boolean = true,
    catStyle: CatStyle = CatStyle.MALE,
    forcedScene: DreamCatScene? = null,
    isMusicPlaying: Boolean = false,
    isMusicPaused: Boolean = false,
    bassEnergy: Float = 0f,
    hasRealAudio: Boolean = false,
    width: Dp = 240.dp,
    onSceneChanged: ((DreamCatScene) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val height = width * (STAGE_H.toFloat() / STAGE_W.toFloat())
    val bankState = remember(dimMode, catStyle) {
        androidx.compose.runtime.mutableStateOf(DreamBitmapCache.getCached(dimMode, catStyle))
    }
    LaunchedEffect(dimMode, catStyle, active) {
        val current = bankState.value
        if (current == null || !current.isValid()) {
            DreamBitmapCache.preloadAsync(dimMode, catStyle) { baked ->
                bankState.value = baked
            }
        }
    }
    val bank = bankState.value?.takeIf { it.isValid() }
    val state = remember {
        DreamCatState().apply {
            val initial = forcedScene ?: DreamCatScene.BALL
            currentScene = initial
            catCol = anchorColFor(initial)
            walkStartCol = catCol
            walkTargetCol = catCol
            ballCol = 40f
            propAlpha = 1f
        }
    }

    // Track latest audio inputs without restarting the frame clock loop.
    val audioPlayingRef = remember { mutableListOf(false) }.apply { this[0] = isMusicPlaying }
    val audioPausedRef = remember { mutableListOf(false) }.apply { this[0] = isMusicPaused }
    val bassRef = remember { FloatArray(1) }.apply { this[0] = bassEnergy }
    val realAudioRef = remember { mutableListOf(false) }.apply { this[0] = hasRealAudio }

    LaunchedEffect(forcedScene) {
        if (forcedScene != null && forcedScene != state.currentScene && state.nextScene != forcedScene) {
            state.manualSceneRequest = forcedScene
        }
    }

    LaunchedEffect(active, forcedScene != null, catStyle, dimMode) {
        // Force immediate redraw whenever style or dim mode swaps the cached bitmap bank.
        state.lastSignature = Long.MIN_VALUE
        state.renderVersion++
        if (!active) return@LaunchedEffect

        val rng = Random(System.nanoTime())
        onSceneChanged?.invoke(state.currentScene)

        var lastTickNs = 0L
        while (true) {
            withFrameNanos { frameNs ->
                if (lastTickNs == 0L) {
                    lastTickNs = frameNs
                    state.renderVersion++
                    return@withFrameNanos
                }

                val musicPlaying = audioPlayingRef[0]
                val musicPaused = audioPausedRef[0]
                val moving = !musicPlaying && !musicPaused && isMovingOnScreen(state)
                val targetIntervalNs = when {
                    musicPlaying && abs(state.vibeBallVelCols) > 0.1f -> MOVE_FRAME_INTERVAL_NS
                    moving -> MOVE_FRAME_INTERVAL_NS
                    musicPaused -> SLEEP_FRAME_INTERVAL_NS
                    state.currentScene == DreamCatScene.SLEEP -> SLEEP_FRAME_INTERVAL_NS
                    else -> SPRITE_FRAME_INTERVAL_NS
                }
                val elapsedNs = frameNs - lastTickNs
                if (elapsedNs < targetIntervalNs) return@withFrameNanos

                val dt = (elapsedNs.toFloat() / NS_PER_SEC.toFloat()).coerceIn(0f, 0.16f)
                lastTickNs = frameNs
                state.totalElapsedSec += dt
                state.spriteTimeSec += dt

                // Priority 1: vibe calmly with active music!
                if (musicPlaying) {
                    updateMusicVibe(state, dt, bassRef[0], realAudioRef[0])
                } else if (musicPaused) {
                    // Music paused: settle calmly and sit (gentle blink every ~4.6s).
                    state.jumpRows = 0f
                    state.vibeBallVelCols = 0f
                    state.facingLeft = false
                    state.pausedBlinkTimerSec = (state.pausedBlinkTimerSec + dt) % 4.6f
                    state.vibeMove = if (state.pausedBlinkTimerSec > 4.2f) VibeMove.BLINK else VibeMove.IDLE
                } else {
                    val manual = state.manualSceneRequest
                    if (manual != null) {
                        state.manualSceneRequest = null
                        startWalkToScene(state, manual)
                    }

                    if (state.phase == DreamPhase.WALKING_TO_SCENE) {
                        state.propAlpha = (state.propAlpha - dt / PROP_FADE_SEC).coerceAtLeast(0f)
                        state.jumpRows = 0f
                        state.walkProgress = (state.walkProgress + dt / state.walkDurationSec).coerceAtMost(1f)
                        val eased = easeInOutSine(state.walkProgress)
                        state.catCol = state.walkStartCol + (state.walkTargetCol - state.walkStartCol) * eased
                        if (state.walkProgress >= 1f) {
                            val dest = state.nextScene ?: DreamCatScene.BALL
                            state.catCol = state.walkTargetCol
                            state.currentScene = dest
                            state.nextScene = null
                            state.phase = DreamPhase.PLAYING_SCENE
                            state.sceneTimeSec = 0f
                            state.ballSubAction = 0
                            state.ballSubTimeSec = 0f
                            state.fishDarted = false
                            state.splashSec = 0f
                            state.jumpRows = 0f
                            state.sceneDurationSec = durationForScene(dest, rng)
                            if (dest == DreamCatScene.WALK_ACROSS) {
                                state.walkStartCol = state.catCol
                                state.facingLeft = state.catCol > 16f
                                state.walkTargetCol = if (state.facingLeft) CENTER_WALK_MIN_COL else CENTER_WALK_MAX_COL
                                state.walkDurationSec = (abs(state.walkTargetCol - state.walkStartCol) / 6f).coerceAtLeast(2.2f)
                                state.walkProgress = 0f
                            } else if (dest == DreamCatScene.BALL) {
                                state.ballCol = (state.catCol + 30f).coerceIn(36f, 46f)
                                state.ballVelCols = 0f
                                state.facingLeft = false
                            } else {
                                state.facingLeft = false
                            }
                            onSceneChanged?.invoke(dest)
                        }
                    } else {
                        state.propAlpha = (state.propAlpha + dt / PROP_FADE_SEC).coerceAtMost(1f)
                        state.sceneTimeSec += dt
                        updateScene(state, dt)

                        if (forcedScene == null && state.sceneTimeSec >= state.sceneDurationSec) {
                            if (state.currentScene == DreamCatScene.SLEEP) {
                                state.lastSleepEndMs = state.totalElapsedSec * 1_000f
                            }
                            val next = pickNextDreamScene(
                                current = state.currentScene,
                                elapsedMs = state.totalElapsedSec * 1_000f,
                                lastSleepEndMs = state.lastSleepEndMs,
                                rng = rng,
                            )
                            startWalkToScene(state, next)
                        }
                    }
                }

                val sig = computeRenderSignature(state, musicPlaying, musicPaused)
                if (sig != state.lastSignature) {
                    state.lastSignature = sig
                    state.renderVersion++
                }
            }
        }
    }

    Canvas(modifier = modifier.size(width = width, height = height)) {
        val version = state.renderVersion
        @Suppress("UNUSED_EXPRESSION")
        version
        if (bank == null) return@Canvas

        val cellPx = (minOf(size.width / STAGE_W, size.height / STAGE_H)).toInt().coerceAtLeast(1)
        val originX = ((size.width - cellPx * STAGE_W) / 2f).roundToInt()
        val originY = ((size.height - cellPx * STAGE_H) / 2f).roundToInt()

        fun drawGridBitmap(
            bmp: ImageBitmap,
            col: Int,
            row: Int,
            alpha: Float = 1f,
        ) {
            if (alpha <= 0.01f) return
            drawImage(
                image = bmp,
                dstOffset = IntOffset(originX + col * cellPx, originY + row * cellPx),
                dstSize = IntSize(bmp.width * cellPx, bmp.height * cellPx),
                alpha = alpha,
                filterQuality = FilterQuality.None,
            )
        }

        val catRow = FLOOR_ROW - 22

        // Music vibe / paused-sit modes (centered calmly inside stage).
        if (isMusicPlaying || isMusicPaused) {
            val vibeCatCol = 14
            val bmp = when (state.vibeMove) {
                VibeMove.BLINK -> bank.vibeBlink
                VibeMove.HEAD_NOD -> bank.vibeNod
                VibeMove.TAIL_SWING -> bank.vibeTail
                VibeMove.PAW_TAP -> bank.vibePawTap
                VibeMove.IDLE -> bank.vibeIdle
            }
            drawGridBitmap(bmp, vibeCatCol, catRow)
            if (isMusicPlaying) {
                drawGridBitmap(bank.ball, state.vibeBallCol.roundToInt(), FLOOR_ROW - 3)
            }
            return@Canvas
        }

        val catCol = state.catCol.roundToInt()
        val drawCatRow = (catRow - state.jumpRows).roundToInt()
        val pAlpha = quantizeAlpha(state.propAlpha)

        if (state.phase == DreamPhase.WALKING_TO_SCENE) {
            val frames = if (state.facingLeft) bank.walkLeft else bank.walkRight
            val idx = ((state.spriteTimeSec * SPRITE_ANIM_FPS).toInt()) % frames.size
            drawGridBitmap(frames[idx], catCol, drawCatRow)
            return@Canvas
        }

        when (state.currentScene) {
            DreamCatScene.BALL -> {
                val bmp = when (state.ballSubAction) {
                    0 -> {
                        val list = if (state.facingLeft) bank.batLeft else bank.batRight
                        list[((state.ballSubTimeSec * 4.5f).toInt()) % list.size]
                    }
                    1 -> {
                        val list = if (state.facingLeft) bank.walkLeft else bank.walkRight
                        list[((state.spriteTimeSec * SPRITE_ANIM_FPS).toInt()) % list.size]
                    }
                    2 -> {
                        val list = if (state.facingLeft) bank.pounceLeft else bank.pounceRight
                        list[((state.ballSubTimeSec / 1.4f) * list.size).toInt().coerceIn(0, list.lastIndex)]
                    }
                    else -> {
                        val list = if (state.facingLeft) bank.rollLeft else bank.rollRight
                        list[((state.ballSubTimeSec * 4f).toInt()) % list.size]
                    }
                }
                drawGridBitmap(bmp, catCol, drawCatRow)
                drawGridBitmap(bank.ball, state.ballCol.roundToInt(), FLOOR_ROW - 3, alpha = pAlpha)
            }

            DreamCatScene.FISH_BOWL -> {
                val bowlLeft = 37
                val bowlTop = FLOOR_ROW - FISH_BOWL_BG.size + 1
                val t = state.sceneTimeSec % 9.0f

                val catBmp = if (t < 4.5f) {
                    val idx = ((t / 4.5f) * bank.fishWatch.size).toInt().coerceIn(0, bank.fishWatch.lastIndex)
                    bank.fishWatch[idx]
                } else {
                    val idx = (((t - 4.5f) / 4.5f) * bank.pawDip.size).toInt().coerceIn(0, bank.pawDip.lastIndex)
                    bank.pawDip[idx]
                }

                drawGridBitmap(bank.fishBowlBg, bowlLeft, bowlTop, alpha = pAlpha)

                val fishFrames = if (state.fishDir >= 0f) bank.fishRight else bank.fishLeft
                val fishFrameIdx = ((state.spriteTimeSec * 4f).toInt()) % fishFrames.size
                val fishCol = bowlLeft + 3 + state.fishOffsetCol.roundToInt()
                val fishRow = bowlTop + 5 + if (sin(state.totalElapsedSec * 2.5).toFloat() > 0.45f) -1 else 0
                drawGridBitmap(fishFrames[fishFrameIdx], fishCol, fishRow, alpha = pAlpha)

                drawGridBitmap(catBmp, catCol, drawCatRow)
                drawGridBitmap(bank.bowlFrontRim, bowlLeft, bowlTop, alpha = pAlpha)

                if (state.splashSec > 0f) {
                    val splashIdx = (((0.7f - state.splashSec) / 0.7f) * bank.splashFrames.size)
                        .toInt()
                        .coerceIn(0, bank.splashFrames.lastIndex)
                    drawGridBitmap(bank.splashFrames[splashIdx], bowlLeft + 1, bowlTop - 3, alpha = pAlpha)
                }
            }

            DreamCatScene.BOX -> {
                val boxLeft = 20
                val boxTop = FLOOR_ROW - BOX_FRONT.size + 1
                val t = state.sceneTimeSec % 9.0f
                val idx = ((t / 9.0f) * bank.boxFrames.size).toInt().coerceIn(0, bank.boxFrames.lastIndex)
                val headBmp = bank.boxFrames[idx]
                if (headBmp != null) {
                    drawGridBitmap(headBmp, boxLeft - 4, boxTop - 13, alpha = pAlpha)
                }
                drawGridBitmap(bank.boxFront, boxLeft, boxTop, alpha = pAlpha)
            }

            DreamCatScene.STRETCH -> {
                val t = state.sceneTimeSec % 8.4f
                val idx = ((t / 8.4f) * bank.stretch.size).toInt().coerceIn(0, bank.stretch.lastIndex)
                drawGridBitmap(bank.stretch[idx], catCol, drawCatRow)
            }

            DreamCatScene.WALK_ACROSS -> {
                val frames = if (state.facingLeft) bank.walkLeft else bank.walkRight
                val idx = ((state.spriteTimeSec * SPRITE_ANIM_FPS).toInt()) % frames.size
                drawGridBitmap(frames[idx], catCol, drawCatRow)
            }

            DreamCatScene.LICK_PAW -> {
                val t = state.sceneTimeSec % 7.2f
                val idx = ((t / 7.2f) * bank.lickPaw.size).toInt().coerceIn(0, bank.lickPaw.lastIndex)
                drawGridBitmap(bank.lickPaw[idx], catCol, drawCatRow)
            }

            DreamCatScene.SLEEP -> {
                val t = state.sceneTimeSec % 5.6f
                val idx = ((t / 5.6f) * bank.sleep.size).toInt().coerceIn(0, bank.sleep.lastIndex)
                val cushionIdx = if (idx in 2..5) 1 else 0
                drawGridBitmap(bank.cushionFrames[cushionIdx], catCol - 1, FLOOR_ROW - 4, alpha = pAlpha)
                drawGridBitmap(bank.sleep[idx], catCol, drawCatRow - 1)

                val zProg = (state.sceneTimeSec / 3.8f) % 1f
                val zAlpha = if (zProg < 0.72f) 1f else quantizeAlpha(1f - (zProg - 0.72f) / 0.28f)
                val zCol = catCol + 24 + (zProg * 6f).roundToInt()
                val zRow = drawCatRow + 9 - (zProg * 9f).roundToInt()
                drawGridBitmap(bank.pixelZ, zCol, zRow, alpha = zAlpha * pAlpha)
            }
        }
    }
}

private fun updateMusicVibe(
    state: DreamCatState,
    dt: Float,
    rawBass: Float,
    hasRealAudio: Boolean,
) {
    // Decay any held beat move back to calm sitting pose.
    if (state.vibeHoldSec > 0f) {
        state.vibeHoldSec = (state.vibeHoldSec - dt).coerceAtLeast(0f)
        if (state.vibeHoldSec == 0f) {
            state.vibeMove = VibeMove.IDLE
        }
    }

    // Slow gentle ball drift with soft bounce inside the small center range.
    if (abs(state.vibeBallVelCols) > 0.1f) {
        var next = state.vibeBallCol + state.vibeBallVelCols * dt
        if (next < 41f) {
            next = 41f
            state.vibeBallVelCols = abs(state.vibeBallVelCols) * 0.65f
        } else if (next > 51f) {
            next = 51f
            state.vibeBallVelCols = -abs(state.vibeBallVelCols) * 0.65f
        }
        state.vibeBallCol = next
        state.vibeBallVelCols *= 0.90f
    } else {
        state.vibeBallVelCols = 0f
    }

    // Smooth bass energy to avoid jitter.
    state.smoothedBass += (rawBass - state.smoothedBass) * 0.22f
    state.baselineBass += (state.smoothedBass - state.baselineBass) * 0.03f

    val sinceBeat = state.totalElapsedSec - state.lastBeatSec
    val triggerBeat = if (hasRealAudio) {
        sinceBeat >= MIN_BEAT_INTERVAL_SEC &&
            state.smoothedBass > 0.34f &&
            state.smoothedBass > state.baselineBass + 0.14f
    } else {
        sinceBeat >= FALLBACK_90_BPM_INTERVAL_SEC
    }

    if (triggerBeat) {
        state.lastBeatSec = state.totalElapsedSec
        state.beatCount++
        state.vibeHoldSec = VIBE_PULSE_HOLD_SEC
        // Strictly one small calm move per beat.
        state.vibeMove = when (state.beatCount % 6) {
            1 -> VibeMove.HEAD_NOD
            2 -> VibeMove.TAIL_SWING
            3 -> VibeMove.HEAD_NOD
            4 -> VibeMove.PAW_TAP
            5 -> VibeMove.TAIL_SWING
            else -> {
                // Occasional slow ball roll!
                val dir = if (state.vibeBallCol > 46f) -1f else 1f
                state.vibeBallVelCols = dir * 8.5f
                VibeMove.PAW_TAP
            }
        }
    }
}

private fun isMovingOnScreen(state: DreamCatState): Boolean = when {
    state.phase == DreamPhase.WALKING_TO_SCENE -> true
    state.currentScene == DreamCatScene.WALK_ACROSS -> true
    state.currentScene == DreamCatScene.BALL &&
        (abs(state.ballVelCols) > 0.4f || state.ballSubAction == 1 || state.ballSubAction == 2) -> true
    state.currentScene == DreamCatScene.FISH_BOWL -> true
    else -> false
}

private fun computeRenderSignature(
    state: DreamCatState,
    musicPlaying: Boolean,
    musicPaused: Boolean,
): Long {
    if (musicPlaying || musicPaused) {
        var h = 31L
        h = h * 31L + if (musicPlaying) 1L else 2L
        h = h * 31L + state.vibeMove.ordinal
        h = h * 31L + state.vibeBallCol.roundToInt()
        return h
    }

    val frameBucket = when {
        state.phase == DreamPhase.WALKING_TO_SCENE -> (state.spriteTimeSec * SPRITE_ANIM_FPS).toInt()
        state.currentScene == DreamCatScene.WALK_ACROSS -> (state.spriteTimeSec * SPRITE_ANIM_FPS).toInt()
        state.currentScene == DreamCatScene.BALL -> when (state.ballSubAction) {
            0 -> (state.ballSubTimeSec * 4.5f).toInt()
            1 -> (state.spriteTimeSec * SPRITE_ANIM_FPS).toInt()
            2 -> (state.ballSubTimeSec * 4.5f).toInt()
            else -> (state.ballSubTimeSec * 4f).toInt()
        }
        state.currentScene == DreamCatScene.FISH_BOWL -> ((state.sceneTimeSec % 9.0f) * 3f).toInt()
        state.currentScene == DreamCatScene.BOX -> (((state.sceneTimeSec % 9.0f) / 9.0f) * BOX_ACTION_FRAMES.size).toInt()
        state.currentScene == DreamCatScene.STRETCH -> (((state.sceneTimeSec % 8.4f) / 8.4f) * STRETCH_ACTION_FRAMES.size).toInt()
        state.currentScene == DreamCatScene.LICK_PAW -> (((state.sceneTimeSec % 7.2f) / 7.2f) * LICK_PAW_ACTION_FRAMES.size).toInt()
        state.currentScene == DreamCatScene.SLEEP -> (state.sceneTimeSec * 2.5f).toInt()
        else -> 0
    }
    var h = 17L
    h = h * 31L + state.phase.ordinal
    h = h * 31L + state.currentScene.ordinal
    h = h * 31L + state.catCol.roundToInt()
    h = h * 31L + state.jumpRows.roundToInt()
    h = h * 31L + if (state.facingLeft) 1L else 0L
    h = h * 31L + state.ballCol.roundToInt()
    h = h * 31L + state.fishOffsetCol.roundToInt()
    h = h * 31L + (state.splashSec * 5f).toInt()
    h = h * 31L + (quantizeAlpha(state.propAlpha) * 8f).roundToInt()
    h = h * 31L + frameBucket
    return h
}

private fun updateScene(state: DreamCatState, dt: Float) {
    when (state.currentScene) {
        DreamCatScene.BALL -> {
            state.ballSubTimeSec += dt
            if (abs(state.ballVelCols) > 0.3f) {
                var nextCol = state.ballCol + state.ballVelCols * dt
                if (nextCol < 32f) {
                    nextCol = 32f
                    state.ballVelCols = abs(state.ballVelCols) * 0.68f
                } else if (nextCol > 50f) {
                    nextCol = 50f
                    state.ballVelCols = -abs(state.ballVelCols) * 0.68f
                }
                state.ballCol = nextCol
                state.ballVelCols *= 0.94f
            } else {
                state.ballVelCols = 0f
            }

            when (state.ballSubAction) {
                0 -> { // Calm bat
                    if (state.ballSubTimeSec in 1.15f..1.35f && abs(state.ballVelCols) < 1f) {
                        val dir = if (state.ballCol > 42f) -1f else 1f
                        state.ballVelCols = dir * 13f
                        state.facingLeft = false
                    }
                    if (state.ballSubTimeSec >= 2.1f) {
                        state.ballSubAction = 1
                        state.ballSubTimeSec = 0f
                    }
                }
                1 -> { // Gentle short chase inside center
                    val desired = (state.ballCol - 22f).coerceIn(8f, 18f)
                    val dx = desired - state.catCol
                    state.facingLeft = dx < -0.5f
                    state.catCol += (if (dx > 0f) 1f else -1f) * minOf(abs(dx), 10f * dt)
                    if (state.ballSubTimeSec >= 2.0f) {
                        state.ballSubAction = 2
                        state.ballSubTimeSec = 0f
                        state.facingLeft = false
                    }
                }
                2 -> { // Soft pounce
                    val p = (state.ballSubTimeSec / 1.4f).coerceIn(0f, 1f)
                    state.jumpRows = sin(p * PI.toFloat()) * 3.5f
                    if (state.ballSubTimeSec in 0.6f..0.75f && abs(state.ballVelCols) < 1f) {
                        state.ballVelCols = 11f
                    }
                    if (state.ballSubTimeSec >= 1.4f) {
                        state.jumpRows = 0f
                        state.ballSubAction = 3
                        state.ballSubTimeSec = 0f
                    }
                }
                else -> { // Happy roll over
                    state.jumpRows = 0f
                    if (state.ballSubTimeSec >= 2.4f) {
                        state.ballSubAction = 0
                        state.ballSubTimeSec = 0f
                    }
                }
            }
        }

        DreamCatScene.FISH_BOWL -> {
            val t = state.sceneTimeSec % 9.0f
            if (t >= 6.4f && t < 6.8f && !state.fishDarted) {
                state.fishDarted = true
                state.fishDir = 1f
                state.splashSec = 0.7f
            } else if (t < 1.2f) {
                state.fishDarted = false
            }
            if (state.splashSec > 0f) {
                state.splashSec = (state.splashSec - dt).coerceAtLeast(0f)
            }
            val speed = if (state.fishDarted) 10f else 2.2f
            state.fishOffsetCol += state.fishDir * speed * dt
            if (state.fishOffsetCol > 6.5f) {
                state.fishOffsetCol = 6.5f
                state.fishDir = -1f
                state.fishDarted = false
            } else if (state.fishOffsetCol < 0.5f) {
                state.fishOffsetCol = 0.5f
                state.fishDir = 1f
            }
        }

        DreamCatScene.WALK_ACROSS -> {
            // Calm stroll strictly inside the small center area (no crossing whole screen).
            state.walkProgress = (state.walkProgress + dt / state.walkDurationSec).coerceAtMost(1f)
            val eased = easeInOutSine(state.walkProgress)
            state.catCol = state.walkStartCol + (state.walkTargetCol - state.walkStartCol) * eased
            if (state.walkProgress >= 1f) {
                state.walkStartCol = state.catCol
                state.facingLeft = !state.facingLeft
                state.walkTargetCol = if (state.facingLeft) CENTER_WALK_MIN_COL else CENTER_WALK_MAX_COL
                state.walkDurationSec = (abs(state.walkTargetCol - state.walkStartCol) / 5.5f).coerceAtLeast(2.4f)
                state.walkProgress = 0f
            }
        }

        DreamCatScene.BOX,
        DreamCatScene.STRETCH,
        DreamCatScene.LICK_PAW,
        DreamCatScene.SLEEP -> {
            state.jumpRows = 0f
        }
    }
}

private fun startWalkToScene(state: DreamCatState, next: DreamCatScene) {
    state.nextScene = next
    state.phase = DreamPhase.WALKING_TO_SCENE
    state.jumpRows = 0f
    state.walkStartCol = state.catCol
    state.walkTargetCol = anchorColFor(next)
    state.walkProgress = 0f
    val dist = abs(state.walkTargetCol - state.walkStartCol)
    state.walkDurationSec = (dist / WALK_SPEED_COLS_PER_SEC).coerceAtLeast(0.85f)
    state.facingLeft = state.walkTargetCol < state.walkStartCol
}

private fun anchorColFor(scene: DreamCatScene): Float = when (scene) {
    DreamCatScene.BALL -> 10f
    DreamCatScene.FISH_BOWL -> 8f
    DreamCatScene.BOX -> 16f
    DreamCatScene.STRETCH -> 16f
    DreamCatScene.WALK_ACROSS -> CENTER_WALK_MIN_COL
    DreamCatScene.LICK_PAW -> 16f
    DreamCatScene.SLEEP -> 16f
}

internal fun dreamSceneDurationForTest(scene: DreamCatScene, rng: Random): Float =
    durationForScene(scene, rng)

private fun durationForScene(scene: DreamCatScene, rng: Random): Float = when (scene) {
    DreamCatScene.SLEEP -> SLEEP_DURATION_MS / 1_000f
    else -> rng.nextLong(SCENE_MIN_MS, SCENE_MAX_MS + 1L) / 1_000f
}

internal fun pickNextDreamScene(
    current: DreamCatScene,
    elapsedMs: Float,
    lastSleepEndMs: Float,
    rng: Random,
): DreamCatScene {
    val canSleep = (elapsedMs - lastSleepEndMs) >= SLEEP_COOLDOWN_MS && current != DreamCatScene.SLEEP
    val candidates = DreamCatScene.entries.filter { scene ->
        scene != current && (scene != DreamCatScene.SLEEP || canSleep)
    }
    return candidates[rng.nextInt(candidates.size)]
}

private fun easeInOutSine(t: Float): Float {
    val c = t.coerceIn(0f, 1f)
    return 0.5f - 0.5f * cos(c * PI.toFloat())
}

private fun quantizeAlpha(alpha: Float): Float = (alpha * 8f).roundToInt().coerceIn(0, 8) / 8f

internal fun dreamCatAllActionsForTest(): Map<String, List<Array<String>>> = mapOf(
    "WALK" to WALK_ACTION_FRAMES.map { it.grid },
    "BAT" to BAT_ACTION_FRAMES.map { it.grid },
    "POUNCE" to POUNCE_ACTION_FRAMES.map { it.grid },
    "ROLL" to ROLL_ACTION_FRAMES.map { it.grid },
    "FISH_WATCH" to FISH_WATCH_ACTION_FRAMES.map { it.grid },
    "PAW_DIP" to PAW_DIP_ACTION_FRAMES.map { it.grid },
    "BOX" to BOX_ACTION_FRAMES.filterNotNull().map { it.grid },
    "STRETCH" to STRETCH_ACTION_FRAMES.map { it.grid },
    "LICK_PAW" to LICK_PAW_ACTION_FRAMES.map { it.grid },
    "SLEEP" to SLEEP_ACTION_FRAMES.map { it.grid },
)

internal fun dreamCatFemaleSampleFramesForTest(): Map<String, Array<String>> = mapOf(
    "SIT_FEMALE" to applyCollarStrap(SIT_WATCH_IDLE, 21, 13),
    "WALK_FEMALE" to applyCollarStrap(WALK_BASE_0, 23, 13),
    "STRETCH_FEMALE" to applyCollarStrap(STRETCH_BOW, 23, 19),
    "ROLL_FEMALE" to applyCollarStrap(ROLL_BASE_0, 20, 19),
    "SLEEP_FEMALE" to applyCollarStrap(SLEEP_REST, 22, 19),
    "PAW_DIP_FEMALE" to applyCollarStrap(PAW_DIP_DOWN, 19, 13),
    "LICK_FEMALE" to applyCollarStrap(LICK_TONGUE, 21, 14),
    "BOX_POPOUT_FEMALE" to applyCollarStrap(BOX_POPOUT, 16, 12),
)

internal fun dreamCatNonFishPropsForTest(): Map<String, Array<String>> = mapOf(
    "BALL" to BALL_SPRITE,
    "FISH_BOWL_BG" to FISH_BOWL_BG,
    "FISH_BOWL_FRONT_RIM" to FISH_BOWL_FRONT_RIM,
    "SPLASH_0" to SPLASH_FRAMES[0],
    "SPLASH_1" to SPLASH_FRAMES[1],
    "SPLASH_2" to SPLASH_FRAMES[2],
    "BOX_FRONT" to BOX_FRONT,
    "CUSHION_0" to CUSHION_FRAMES[0],
    "CUSHION_1" to CUSHION_FRAMES[1],
    "PIXEL_Z" to PIXEL_Z,
)
