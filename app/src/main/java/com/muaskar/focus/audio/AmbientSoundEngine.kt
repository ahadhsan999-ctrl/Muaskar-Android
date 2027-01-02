package com.muaskar.focus.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/**
 * 100% Offline procedural focus soundscape synthesizer matching desktop V6 Web Audio mixer:
 * - "rain": soft filtered rain noise
 * - "brown": deep brown noise for reading/math
 * - "waves": gentle oscillating ocean waves
 * - "drone": warm 144/216/288 Hz harmonic focus chord
 * Zero MP3 assets, zero internet permissions.
 */
class AmbientSoundEngine {

    @Volatile
    private var running = false

    @Volatile
    private var currentKind = "off"

    @Volatile
    private var volume = 0.55f

    private var worker: Thread? = null
    private var track: AudioTrack? = null

    fun setVolume(percent: Int) {
        volume = (percent.coerceIn(0, 100) / 100f)
    }

    fun play(kind: String, volumePercent: Int = (volume * 100).toInt()) {
        setVolume(volumePercent)
        if (kind == "off" || kind.isBlank()) {
            stop()
            return
        }
        if (running && currentKind == kind) {
            return
        }
        stop()
        currentKind = kind
        running = true

        val sampleRate = 22050
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(2048)

        val audioTrack = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(minBuf * 2)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (_: Exception) {
            running = false
            return
        }

        track = audioTrack
        worker = Thread {
            val buffer = ShortArray(1024)
            var brown = 0.0
            var lp = 0.0
            var lp2 = 0.0
            var phase = 0L
            val rng = Random(System.currentTimeMillis())

            try {
                audioTrack.play()
                while (running) {
                    val vol = volume
                    for (i in buffer.indices) {
                        val t = (phase + i).toDouble() / sampleRate.toDouble()
                        val sample: Double = when (currentKind) {
                            "rain" -> {
                                val white = rng.nextDouble(-1.0, 1.0)
                                lp = lp * 0.78 + white * 0.22
                                val shimmer = white - lp
                                val burst = 0.85 + 0.15 * sin(2.0 * PI * 0.23 * t)
                                (lp * 0.42 + shimmer * 0.14) * burst
                            }
                            "brown" -> {
                                val white = rng.nextDouble(-1.0, 1.0)
                                brown = (brown + 0.025 * white) / 1.025
                                brown * 2.2
                            }
                            "waves" -> {
                                val white = rng.nextDouble(-1.0, 1.0)
                                lp2 = lp2 * 0.94 + white * 0.06
                                val swell = 0.28 + 0.72 * ((sin(2.0 * PI * 0.11 * t) + 1.0) * 0.5)
                                lp2 * 1.45 * swell
                            }
                            "drone" -> {
                                val f1 = sin(2.0 * PI * 144.0 * t)
                                val f2 = sin(2.0 * PI * 216.0 * t) * 0.55
                                val f3 = sin(2.0 * PI * 288.0 * t) * 0.28
                                val breath = 0.82 + 0.18 * sin(2.0 * PI * 0.18 * t)
                                (f1 + f2 + f3) * 0.19 * breath
                            }
                            else -> 0.0
                        }
                        val scaled = (sample * vol * 18500.0).coerceIn(-32767.0, 32767.0)
                        buffer[i] = scaled.toInt().toShort()
                    }
                    phase += buffer.size
                    if (running) {
                        audioTrack.write(buffer, 0, buffer.size)
                    }
                }
            } catch (_: Exception) {
            } finally {
                try {
                    audioTrack.stop()
                } catch (_: Exception) {
                }
                try {
                    audioTrack.release()
                } catch (_: Exception) {
                }
            }
        }.apply {
            isDaemon = true
            name = "MuaskarAmbientAudio"
            start()
        }
    }

    fun getActiveKind(): String = if (running) currentKind else "off"

    fun stop() {
        running = false
        currentKind = "off"
        worker?.interrupt()
        worker = null
        track = null
    }
}
