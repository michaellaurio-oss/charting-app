package com.laurio.charting.speech

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.sqrt

/**
 * Plays part of a visit recording (the 16 kHz mono WAV files [VisitRecorder] saves). Silence at the start and end
 * of the requested stretch is trimmed, so a tap plays the words, not the pause before them. One clip at a time;
 * [playingKey] says which one, so the screen can show Stop on the right button.
 */
class ClipPlayer {
    private val _playingKey = MutableStateFlow<String?>(null)
    val playingKey: StateFlow<String?> = _playingKey

    @Volatile private var generation = 0

    fun play(key: String, path: String, fromMs: Long, toMs: Long) {
        val my = synchronized(this) { ++generation }
        _playingKey.value = key
        Thread({ run(my, path, fromMs, toMs) }, "clip-player").apply { isDaemon = true; start() }
    }

    fun stop() {
        synchronized(this) { generation++ }
        _playingKey.value = null
    }

    private fun current(my: Int) = generation == my

    private fun run(my: Int, path: String, fromMs: Long, toMs: Long) {
        var track: AudioTrack? = null
        try {
            val file = File(path)
            if (!file.exists()) return
            val pcm = RandomAccessFile(file, "r").use { raf ->
                val dataLen = (raf.length() - HEADER).coerceAtLeast(0)
                val from = (msToBytes(fromMs)).coerceIn(0, dataLen)
                val to = (msToBytes(toMs)).coerceIn(from, dataLen)
                val buf = ByteArray((to - from).toInt())
                raf.seek(HEADER + from)
                raf.readFully(buf)
                buf
            }
            val (start, end) = speechBounds(pcm)
            if (end <= start || !current(my)) return

            val min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val t = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(RATE)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(maxOf(min, 6400))
                .build()
            track = t
            t.play()
            var off = start
            while (off < end && current(my)) {
                val n = t.write(pcm, off, minOf(3200, end - off))
                if (n <= 0) break
                off += n
            }
            if (!current(my)) {
                t.pause()
                t.flush()
                return
            }
            // In stream mode stop() lets the written audio finish; wait for it before releasing.
            t.stop()
            val frames = (end - start) / 2
            val deadline = System.currentTimeMillis() + frames * 1000L / RATE + 1500
            while (current(my) && t.playbackHeadPosition < frames && System.currentTimeMillis() < deadline) {
                Thread.sleep(50)
            }
            if (!current(my)) {
                runCatching { t.pause() }
                runCatching { t.flush() }
            }
        } catch (e: Exception) {
            // A missing or unreadable file just plays nothing.
        } finally {
            track?.let { runCatching { it.release() } }
            synchronized(this) { if (current(my)) _playingKey.value = null }
        }
    }

    companion object {
        private const val RATE = 16000
        private const val HEADER = 44L

        private fun msToBytes(ms: Long): Long = (ms.coerceAtLeast(0) * RATE / 1000) * 2

        /** Byte range from a little before the first loud 20 ms frame to a little after the last. */
        private fun speechBounds(pcm: ByteArray): Pair<Int, Int> {
            val frameBytes = 640
            val frames = pcm.size / frameBytes
            if (frames == 0) return Pair(0, pcm.size and 1.inv())
            val rms = DoubleArray(frames) { f ->
                var sum = 0.0
                var i = f * frameBytes
                val stop = i + frameBytes
                while (i + 1 < stop) {
                    val s = ((pcm[i + 1].toInt() shl 8) or (pcm[i].toInt() and 0xFF)).toShort().toDouble()
                    sum += s * s
                    i += 2
                }
                sqrt(sum / (frameBytes / 2))
            }
            val loudest = rms.maxOrNull() ?: 0.0
            if (loudest < 250) return Pair(0, pcm.size and 1.inv())   // all quiet: play it as is
            val threshold = maxOf(250.0, loudest * 0.12)
            val first = rms.indexOfFirst { it > threshold }
            val last = rms.indexOfLast { it > threshold }
            val pad = 8000   // 250 ms
            val start = (first * frameBytes - pad).coerceAtLeast(0)
            val end = ((last + 1) * frameBytes + pad).coerceAtMost(pcm.size)
            return Pair(start and 1.inv(), end and 1.inv())
        }
    }
}
