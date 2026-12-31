package com.example.dynamicisland

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.audiofx.Visualizer
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.hypot
import kotlin.math.ln

/**
 * Local playback FFT visualizer (audio session 0) powering beat-reactive bars and dream cat vibe.
 *
 * All Visualizer creation, enable, and release binder IPC runs strictly on a dedicated
 * single-thread background executor so [setActive] and [release] return immediately on the
 * main thread without stalling screen wake or DreamService teardown.
 */
class AudioBeatMonitor(private val context: Context) {

    var usingRealAudio by mutableStateOf(false)
        private set

    var levels by mutableStateOf(floatArrayOf(0.25f, 0.35f, 0.3f, 0.25f))
        private set

    private val appContext = context.applicationContext
    private var visualizer: Visualizer? = null
    private val smoothed = FloatArray(4) { 0.22f }
    private val generation = AtomicInteger(0)

    @Volatile
    private var desiredActive = false

    fun setActive(active: Boolean) {
        if (desiredActive == active && (!active && visualizer == null)) return
        desiredActive = active
        val token = generation.incrementAndGet()

        if (!active) {
            usingRealAudio = false
            sharedExecutor.execute { releaseInternal() }
            return
        }

        val hasPermission = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasPermission) {
            usingRealAudio = false
            return
        }

        sharedExecutor.execute {
            if (!desiredActive || generation.get() != token) return@execute
            if (visualizer != null) return@execute

            runCatching {
                val v = Visualizer(0).apply {
                    val range = Visualizer.getCaptureSizeRange()
                    captureSize = range[0].coerceAtLeast(128).coerceAtMost(range[1])
                    setDataCaptureListener(
                        object : Visualizer.OnDataCaptureListener {
                            override fun onWaveFormDataCapture(
                                visualizer: Visualizer?,
                                waveform: ByteArray?,
                                samplingRate: Int
                            ) = Unit

                            override fun onFftDataCapture(
                                visualizer: Visualizer?,
                                fft: ByteArray?,
                                samplingRate: Int
                            ) {
                                if (!desiredActive || fft == null || fft.size < 10) return
                                updateBandsFromFft(fft)
                            }
                        },
                        Visualizer.getMaxCaptureRate() / 2,
                        false,
                        true
                    )
                    enabled = true
                }
                if (!desiredActive || generation.get() != token) {
                    runCatching {
                        v.enabled = false
                        v.setDataCaptureListener(null, 0, false, false)
                        v.release()
                    }
                    return@execute
                }
                visualizer = v
                usingRealAudio = true
            }.onFailure { error ->
                Log.w(TAG, "Visualizer(0) unavailable; using fallback animation", error)
                releaseInternal()
            }
        }
    }

    private fun updateBandsFromFft(fft: ByteArray) {
        val bins = fft.size / 2
        if (bins < 8) return
        val splits = intArrayOf(1, 3, 7, 16, bins.coerceAtLeast(17))
        val next = FloatArray(4)
        for (band in 0 until 4) {
            val start = splits[band].coerceIn(1, bins - 1)
            val end = splits[band + 1].coerceIn(start + 1, bins)
            var sum = 0f
            var count = 0
            for (i in start until end) {
                val r = fft[i * 2].toFloat()
                val im = fft[i * 2 + 1].toFloat()
                sum += hypot(r, im)
                count++
            }
            val avg = if (count > 0) sum / count else 0f
            val normalized = (ln(1f + avg * 0.45f) / 3.8f).coerceIn(0.18f, 1.0f)
            val prev = smoothed[band]
            val factor = if (normalized > prev) 0.58f else 0.24f
            val value = prev + (normalized - prev) * factor
            smoothed[band] = value
            next[band] = value
        }
        levels = next
    }

    fun release() {
        desiredActive = false
        generation.incrementAndGet()
        usingRealAudio = false
        sharedExecutor.execute { releaseInternal() }
    }

    private fun releaseInternal() {
        val current = visualizer ?: return
        visualizer = null
        usingRealAudio = false
        runCatching {
            current.enabled = false
            current.setDataCaptureListener(null, 0, false, false)
            current.release()
        }
    }

    companion object {
        private const val TAG = "DynamicIsland"
        private val sharedExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "AudioBeatVisualizer").apply { isDaemon = true }
        }
    }
}
