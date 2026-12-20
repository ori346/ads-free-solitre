package com.adfree.solitaire.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * Synthesizes crisp, lightweight offline card sound effects directly into PCM buffers
 * via [AudioTrack] with zero external assets or permissions.
 */
object SoundEffects {
    private const val SAMPLE_RATE = 22_050
    private const val MAX_AMPLITUDE = 11_000.0
    private const val TWO_PI = 2.0 * PI

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val cardSlidePcm: ShortArray by lazy { synthesizeCardSlide() }
    private val cardFlipPcm: ShortArray by lazy { synthesizeCardFlip() }
    private val invalidThudPcm: ShortArray by lazy { synthesizeInvalidThud() }
    private val winArpeggioPcm: ShortArray by lazy { synthesizeWinArpeggio() }

    /** Plays a soft card slide/snap click. */
    fun playCardMove(enabled: Boolean) {
        if (!enabled) return
        playAsync(cardSlidePcm)
    }

    /** Plays a crisp card flip sound. */
    fun playCardFlip(enabled: Boolean) {
        if (!enabled) return
        playAsync(cardFlipPcm)
    }

    /** Plays a rising musical chime pitched according to the foundation card rank (1..13). */
    fun playFoundationChime(enabled: Boolean, rank: Int) {
        if (!enabled) return
        val clamped = rank.coerceIn(1, 13)
        playAsync(synthesizeFoundationChime(clamped))
    }

    /** Plays a subtle low tap for an invalid move. */
    fun playInvalid(enabled: Boolean) {
        if (!enabled) return
        playAsync(invalidThudPcm)
    }

    /** Plays a warm major arpeggio on victory. */
    fun playWin(enabled: Boolean) {
        if (!enabled) return
        playAsync(winArpeggioPcm)
    }

    private fun playAsync(pcm: ShortArray) {
        scope.launch {
            runCatching {
                val track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_GAME)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build(),
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build(),
                    )
                    .setBufferSizeInBytes(pcm.size * Short.SIZE_BYTES)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()
                try {
                    track.write(pcm, 0, pcm.size)
                    track.play()
                    val durationMs = (pcm.size * 1_000L / SAMPLE_RATE) + 30L
                    Thread.sleep(durationMs)
                } finally {
                    runCatching { track.stop() }
                    track.release()
                }
            }
        }
    }

    private fun synthesizeCardSlide(): ShortArray {
        val count = (SAMPLE_RATE * 0.045).toInt()
        var lfsr = 0x5EED_1234
        return ShortArray(count) { i ->
            val t = i.toDouble() / SAMPLE_RATE
            val env = exp(-t * 85.0)
            lfsr = lfsr * 1664525 + 1013904223
            val noise = ((lfsr shr 16) and 0xFFFF) / 32768.0 - 1.0
            val tone = sin(TWO_PI * (420.0 - t * 2200.0).coerceAtLeast(180.0) * t)
            val sample = (noise * 0.35 + tone * 0.65) * env * MAX_AMPLITUDE * 0.55
            sample.toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
    }

    private fun synthesizeCardFlip(): ShortArray {
        val count = (SAMPLE_RATE * 0.055).toInt()
        var lfsr = 0x1357_9BDF
        return ShortArray(count) { i ->
            val t = i.toDouble() / SAMPLE_RATE
            val env = sin(PI * (i.toDouble() / count)) * exp(-t * 35.0)
            lfsr = lfsr * 1664525 + 1013904223
            val noise = ((lfsr shr 16) and 0xFFFF) / 32768.0 - 1.0
            val snap = sin(TWO_PI * (650.0 + t * 1800.0) * t)
            val sample = (noise * 0.45 + snap * 0.55) * env * MAX_AMPLITUDE * 0.6
            sample.toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
    }

    private fun synthesizeFoundationChime(rank: Int): ShortArray {
        val count = (SAMPLE_RATE * 0.14).toInt()
        // Pentatonic-inspired ascending scale from C5 upward
        val semitones = doubleArrayOf(0.0, 2.0, 4.0, 5.0, 7.0, 9.0, 11.0, 12.0, 14.0, 16.0, 17.0, 19.0, 24.0)
        val semi = semitones[(rank - 1).coerceIn(0, semitones.lastIndex)]
        val freq = 523.25 * Math.pow(2.0, semi / 12.0)
        return ShortArray(count) { i ->
            val t = i.toDouble() / SAMPLE_RATE
            val env = (1.0 - exp(-t * 250.0)) * exp(-t * 22.0)
            val wave = sin(TWO_PI * freq * t) * 0.75 + sin(TWO_PI * freq * 2.0 * t) * 0.25
            val sample = wave * env * MAX_AMPLITUDE * 0.7
            sample.toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
    }

    private fun synthesizeInvalidThud(): ShortArray {
        val count = (SAMPLE_RATE * 0.06).toInt()
        return ShortArray(count) { i ->
            val t = i.toDouble() / SAMPLE_RATE
            val env = exp(-t * 65.0)
            val wave = sin(TWO_PI * 155.0 * t)
            val sample = wave * env * MAX_AMPLITUDE * 0.45
            sample.toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
    }

    private fun synthesizeWinArpeggio(): ShortArray {
        val notes = doubleArrayOf(523.25, 659.25, 783.99, 1046.50)
        val noteLen = (SAMPLE_RATE * 0.095).toInt()
        val tailLen = (SAMPLE_RATE * 0.22).toInt()
        val total = notes.size * noteLen + tailLen
        return ShortArray(total) { i ->
            var mix = 0.0
            for (n in notes.indices) {
                val start = n * noteLen
                if (i >= start) {
                    val t = (i - start).toDouble() / SAMPLE_RATE
                    val env = (1.0 - exp(-t * 200.0)) * exp(-t * 10.0)
                    mix += (sin(TWO_PI * notes[n] * t) * 0.8 + sin(TWO_PI * notes[n] * 2.0 * t) * 0.2) * env
                }
            }
            val sample = (mix / 2.2) * MAX_AMPLITUDE * 0.7
            sample.toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
    }
}
