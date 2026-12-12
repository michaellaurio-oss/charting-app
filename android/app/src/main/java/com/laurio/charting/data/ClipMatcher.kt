package com.laurio.charting.data

import java.io.File
import java.io.RandomAccessFile
import java.util.Locale
import kotlin.math.sqrt

/** A stretch of a visit recording to play: the part a chart value came from, and the whole line around it. */
data class AudioClip(
    val path: String,
    val fromMs: Long,
    val toMs: Long,
    val lineSeq: Int,
    val lineFromMs: Long,
    val lineToMs: Long,
)

/**
 * Finds where a source snippet ("scant serous drainage on old dressing") was spoken. The AI quotes the dictation
 * but may fix a misheard word, so the snippet is matched word by word against each spoken line, allowing some
 * words not to match. Within the best line, the recognizer's pieces (each with the time it ended) narrow it to
 * the few seconds that hold those words; older lines without pieces fall back to a proportional estimate.
 */
object ClipMatcher {

    data class SegmentAudio(
        val seq: Int,
        val text: String,
        val path: String,
        val startMs: Long,
        val endMs: Long,
        val pieces: List<LineAudio.Piece>?,
    )

    /** The on-device recognizer reports a piece 0.75 to 1 s after the words end (measured on his Flip6), so a
     *  piece's audio runs from about this long before the previous piece arrived to this long before its own. */
    private const val LAG_MS = 700L
    private const val PAD_MS = 1000L
    private const val MIN_SCORE = 0.4

    fun words(s: String): List<String> =
        s.lowercase(Locale.US).split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }

    fun find(said: String, segments: List<SegmentAudio>): AudioClip? {
        val want = words(said)
        if (want.isEmpty()) return null
        var best: SegmentAudio? = null
        var bestFirst = 0
        var bestLast = 0
        var bestScore = 0.0
        for (seg in segments) {
            val w = words(seg.text)
            if (w.isEmpty()) continue
            val window = want.size + 3
            for (i in w.indices) {
                val end = minOf(w.size, i + window)
                val used = BooleanArray(end - i)
                var matched = 0
                var first = -1
                var last = -1
                for (x in want) {
                    for (k in i until end) {
                        if (!used[k - i] && w[k] == x) {
                            used[k - i] = true
                            matched++
                            if (first < 0 || k < first) first = k
                            if (k > last) last = k
                            break
                        }
                    }
                }
                val score = matched.toDouble() / want.size
                // Equal scores: take the tightest stretch, so a repeated word ("124 over 74 standing 118 over 72")
                // doesn't pull the clip back to its earlier use.
                val tighter = score == bestScore && best != null && last - first < bestLast - bestFirst
                if (score > bestScore || tighter) {
                    bestScore = score
                    best = seg
                    bestFirst = first
                    bestLast = last
                }
            }
        }
        val seg = best ?: return null
        if (bestScore < MIN_SCORE) return null

        val pieces = seg.pieces
        // Word positions of the match within the stretch chosen below, to narrow it further by voice.
        var subFirst = bestFirst
        var subLast = bestLast
        var subCount = words(seg.text).size
        var pa_ = 0
        var pb_ = 0
        val (from, to) = if (!pieces.isNullOrEmpty()) {
            // Which pieces hold the first and last matched word.
            var cum = 0
            var pa = -1
            var pb = -1
            pieces.forEachIndexed { k, p ->
                val n = words(p.text).size
                if (pa < 0 && bestFirst < cum + n) pa = k
                if (pb < 0 && bestLast < cum + n) pb = k
                cum += n
            }
            if (pa < 0) pa = pieces.lastIndex
            if (pb < 0) pb = pieces.lastIndex
            val before = pieces.take(pa).sumOf { words(it.text).size }
            subFirst = bestFirst - before
            subLast = bestLast - before
            subCount = (pa..pb).sumOf { words(pieces[it].text).size }
            pa_ = pa
            pb_ = pb
            val start = if (pa == 0) seg.startMs else pieces[pa - 1].endMs - LAG_MS
            Pair(start, pieces[pb].endMs - LAG_MS)
        } else {
            // No pieces saved: assume the words are spread evenly across the line.
            val total = words(seg.text).size.coerceAtLeast(1)
            val dur = seg.endMs - seg.startMs
            Pair(
                seg.startMs + dur * bestFirst / total - PAD_MS,
                seg.startMs + dur * (bestLast + 1) / total + PAD_MS,
            )
        }
        var clipFrom = from.coerceIn(seg.startMs, seg.endMs)
        var clipTo = to.coerceIn(seg.startMs, seg.endMs)
        // Place the words by speaking time inside the stretch (several values said in one breath share a piece),
        // and snap the edges to pauses so a clip neither opens on the previous word nor runs into the next.
        if (!pieces.isNullOrEmpty() && subCount > 0 && clipTo > clipFrom) {
            // Weight words by how long they take to say: "124" is "one twenty-four", far longer than "no".
            val stretchWords = (pa_..pb_).flatMap { words(pieces[it].text) }
            val w = stretchWords.map { syllables(it) }
            val total = w.sum().coerceAtLeast(1).toDouble()
            val fa = w.take(subFirst.coerceAtLeast(0)).sum() / total
            val fb = w.take((subLast + 1).coerceAtMost(w.size)).sum() / total
            byVoice(seg.path, clipFrom, clipTo, fa, fb, subFirst <= 0, subLast + 1 >= stretchWords.size)
                ?.let { (a, b) ->
                    clipFrom = a
                    clipTo = b
                }
        }
        return AudioClip(
            path = seg.path,
            fromMs = clipFrom,
            toMs = clipTo,
            lineSeq = seg.seq,
            lineFromMs = seg.startMs,
            lineToMs = seg.endMs,
        )
    }

    /** Rough spoken length of a word: vowel groups, or for a number about 1.5 syllables per digit. */
    private fun syllables(w: String): Int {
        if (w.all { it.isDigit() }) return maxOf(2, Math.round(1.5 * w.length).toInt())
        var k = Regex("[aeiouy]+").findAll(w).count()
        if (w.endsWith("e") && k > 1 && !w.endsWith("le") && !w.endsWith("ee")) k--
        return maxOf(1, k)
    }

    /**
     * Narrows [fromMs, toMs] (the recognizer pieces holding the words) to the words themselves. [startFrac] and
     * [endFrac] say where the words sit in the stretch by spoken length; they're placed on the voiced audio
     * (20 ms frames louder than 7% of the loudest), then each edge snaps to the nearest pause of 160 ms or more,
     * looking up to 1 s outside the stretch. Tuned against forced alignment of a real recording: within about
     * 0.1 s on every vital sign. Null if the audio can't be read.
     */
    private fun byVoice(
        path: String,
        fromMs: Long,
        toMs: Long,
        startFrac: Double,
        endFrac: Double,
        startsStretch: Boolean,
        endsStretch: Boolean,
    ): Pair<Long, Long>? {
        val rate = 16000
        val frameMs = 20
        val frameBytes = rate * 2 * frameMs / 1000
        val margin = 1000L
        val readFrom = (fromMs - margin).coerceAtLeast(0)
        val pcm = try {
            RandomAccessFile(File(path), "r").use { raf ->
                val dataLen = (raf.length() - 44).coerceAtLeast(0)
                val a = (readFrom * rate / 1000 * 2).coerceIn(0, dataLen)
                val b = ((toMs + margin) * rate / 1000 * 2).coerceIn(a, dataLen)
                ByteArray((b - a).toInt()).also {
                    raf.seek(44 + a)
                    raf.readFully(it)
                }
            }
        } catch (e: Exception) {
            return null
        }
        val frames = pcm.size / frameBytes
        val core0 = ((fromMs - readFrom) / frameMs).toInt().coerceIn(0, frames)
        val core1 = ((toMs - readFrom) / frameMs).toInt().coerceIn(core0, frames)
        if (core1 - core0 < 5) return null
        val rms = DoubleArray(frames) { f ->
            var sum = 0.0
            var i = f * frameBytes
            val stop = i + frameBytes
            while (i + 1 < stop) {
                val v = ((pcm[i + 1].toInt() shl 8) or (pcm[i].toInt() and 0xFF)).toShort().toDouble()
                sum += v * v
                i += 2
            }
            sqrt(sum / (frameBytes / 2))
        }
        var loudest = 0.0
        for (f in core0 until core1) if (rms[f] > loudest) loudest = rms[f]
        if (loudest < 250) return null
        val threshold = maxOf(250.0, loudest * 0.07)
        val voiced = (core0 until core1).filter { rms[it] > threshold }
        if (voiced.size < 5) return null
        fun at(frac: Double): Int = voiced[(frac * voiced.size).toInt().coerceIn(0, voiced.size - 1)]

        val minGap = 8
        fun quiet(f: Int) = f < 0 || f >= frames || rms[f] <= threshold
        fun gapEndsAt(f: Int) = (f - minGap + 1..f).all { quiet(it) }
        fun gapStartsAt(f: Int) = (f until f + minGap).all { quiet(it) }
        val reach = 40   // 800 ms
        val shift = 0.02

        val est0 = if (startsStretch) voiced.first() else at(startFrac + shift)
        var start = est0
        for (d in 0..reach) {
            // At equal distance prefer the later pause: opening on the previous word is the worse mistake.
            val hit = listOf(est0 + d, est0 - d).firstOrNull { it in 1 until frames && !quiet(it) && gapEndsAt(it - 1) }
            if (hit != null) { start = hit; break }
        }
        val est1 = if (endsStretch) voiced.last() else at(endFrac - shift)
        var end = est1
        for (d in 0..reach) {
            // Prefer the earlier pause: running into the next reading is worse than ending a beat early.
            val hit = listOf(est1 - d, est1 + d).firstOrNull { it in 0 until frames - 1 && !quiet(it) && gapStartsAt(it + 1) }
            if (hit != null) { end = hit; break }
        }
        if (end < start) end = maxOf(est1, start)
        val startMs = readFrom + start * frameMs - 120L
        val endMs = readFrom + (end + 1) * frameMs + 150L
        return Pair(startMs.coerceAtLeast(readFrom), endMs.coerceAtMost(toMs + margin))
    }
}
