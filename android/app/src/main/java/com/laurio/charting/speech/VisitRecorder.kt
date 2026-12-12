package com.laurio.charting.speech

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import com.laurio.charting.data.LineAudio
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.LinkedBlockingQueue
import kotlin.math.sqrt

/**
 * Records a visit and turns speech into lines handed to [onLine] (which charts them). The recognizer reports a
 * piece at every small breath ("Pull 76 regular", "Rest 16"), so pieces are joined into one line until the nurse
 * has been quiet for [JOIN_MS], or the line gets long.
 *
 * Best case (Android 13+): the app records the microphone itself, saves it as a WAV file (kept until the visit is
 * signed, for tap-to-source playback in Phase 4), and feeds the same audio to the phone's speech recognizer through
 * a pipe. It tries, in order:
 *  1. ON_DEVICE: the phone's on-device recognizer, fed our audio (free, nothing leaves the phone).
 *  2. GOOGLE_AUDIO: the phone's default recognizer (usually Google's), fed our audio.
 *  3. GOOGLE_MIC: the default recognizer listening to the microphone itself. Audio can't be saved this way.
 * It drops to the next one if a mode fails before it has heard anything.
 *
 * Lives as long as the app (one recording at a time); [RecordingService] keeps the app running with the screen off
 * or the phone closed. All recognizer calls happen on the main thread.
 */
class VisitRecorder(
    private val context: Context,
    private val onLine: (visitId: Long, text: String, audio: LineAudio) -> Unit,
) {
    enum class Mode(val label: String, val ownAudio: Boolean, val dbEngine: String) {
        ON_DEVICE("On-device speech · audio saved", true, "on_device"),
        GOOGLE_AUDIO("Google speech · audio saved", true, "cloud"),
        GOOGLE_MIC("Google speech · audio not saved on this phone", false, "cloud"),
    }

    enum class Phase { IDLE, STARTING, LISTENING, FINISHING }

    data class State(
        val visitId: Long? = null,        // while idle: the visit the last message belongs to
        val phase: Phase = Phase.IDLE,
        val mode: Mode? = null,
        val partial: String = "",         // words heard so far in the current line
        val level: Float = 0f,            // 0..1, how loud the microphone is
        val startedAtMs: Long = 0L,       // SystemClock.elapsedRealtime() at Record
        val lines: Int = 0,
        val mic: String? = null,          // which microphone is recording: "phone" or the headset's name
        val message: String? = null,
    ) {
        val active: Boolean get() = phase != Phase.IDLE
    }

    private val main = Handler(Looper.getMainLooper())
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    private var recognizer: SpeechRecognizer? = null
    private var mode: Mode? = null
    private var capture: Capture? = null
    private var readEnd: ParcelFileDescriptor? = null
    private var modeWorked = false
    private var errorsInARow = 0
    /** A recognition session is open; guards against a recognizer reporting the end of one session twice. */
    private var listening = false
    private var segmentStartMs = 0L
    /** Bumped whenever the recognizer is replaced, so callbacks from an old one are ignored. */
    private var sessionId = 0

    private val finishTimeout = Runnable { if (_state.value.phase == Phase.FINISHING) finish() }

    // The line being built from pieces, sent when the nurse pauses.
    private val pendingParts = ArrayList<String>()
    /** When each piece's result arrived (ms into the recording), for playing part of a line later. */
    private val pendingEnds = ArrayList<Long>()
    private var pendingStartMs: Long? = null
    private var pendingEndMs: Long? = null
    private var pendingCapture: Capture? = null
    private var pendingMode: Mode? = null
    private val commitRunnable = Runnable { commitPending() }

    /** Words the recognizer should expect on this recording (patient name, medications, charting terms). */
    private var biasing: ArrayList<String> = ArrayList()

    fun start(visitId: Long, expectWords: List<String> = emptyList()) {
        if (_state.value.active) return
        biasing = ArrayList(expectWords)
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            _state.value = State(visitId = visitId, message = "The app needs the microphone to record.")
            return
        }
        val first = firstMode()
        if (first == null) {
            _state.value = State(visitId = visitId, message = "This phone has no speech recognition service. Typing still works.")
            return
        }
        segmentStartMs = 0L
        _state.value = State(visitId = visitId, phase = Phase.STARTING, startedAtMs = SystemClock.elapsedRealtime())
        RecordingService.start(context)
        startMode(first, visitId)
    }

    /** Stops listening. The last words still being recognized are added before it ends. */
    fun stop() {
        val st = _state.value
        if (!st.active || st.phase == Phase.FINISHING) return
        _state.update { it.copy(phase = Phase.FINISHING) }
        main.postDelayed(finishTimeout, 5000)
        val c = capture
        if (mode?.ownAudio == true && c != null) {
            // Ending the audio makes the recognizer deliver its last words and end the session.
            c.stop()
            if (readEnd == null) finish()   // between sessions: nothing left to wait for
        } else {
            try {
                recognizer?.stopListening() ?: finish()
            } catch (e: Exception) {
                finish()
            }
        }
    }

    // ---------------- Modes ----------------

    private fun firstMode(): Mode? = when {
        Build.VERSION.SDK_INT >= 33 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context) -> Mode.ON_DEVICE
        Build.VERSION.SDK_INT >= 33 && SpeechRecognizer.isRecognitionAvailable(context) -> Mode.GOOGLE_AUDIO
        SpeechRecognizer.isRecognitionAvailable(context) -> Mode.GOOGLE_MIC
        else -> null
    }

    private fun nextMode(m: Mode): Mode? = when (m) {
        Mode.ON_DEVICE -> if (SpeechRecognizer.isRecognitionAvailable(context)) Mode.GOOGLE_AUDIO else null
        Mode.GOOGLE_AUDIO -> Mode.GOOGLE_MIC
        Mode.GOOGLE_MIC -> null
    }

    // ---------------- Headset microphone ----------------
    // Android gives apps the phone's own mic unless they ask for a Bluetooth headset's, the way calls do.
    // An earbud mic hears mostly the nurse and much less of the room (TV, family talking).

    private val audioManager: AudioManager = context.getSystemService(AudioManager::class.java)
    private var usingHeadset = false

    /** Routes recording to a connected Bluetooth headset if there is one; returns its input device. */
    private fun routeToHeadset(): AudioDeviceInfo? {
        if (Build.VERSION.SDK_INT < 31) return null
        return try {
            val dev = audioManager.availableCommunicationDevices.firstOrNull {
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
            } ?: return null
            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            if (!audioManager.setCommunicationDevice(dev)) {
                audioManager.mode = AudioManager.MODE_NORMAL
                return null
            }
            usingHeadset = true
            audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.type == dev.type } ?: dev
        } catch (e: Exception) {
            null
        }
    }

    private fun releaseHeadset() {
        if (!usingHeadset) return
        usingHeadset = false
        if (Build.VERSION.SDK_INT >= 31) runCatching { audioManager.clearCommunicationDevice() }
        runCatching { audioManager.mode = AudioManager.MODE_NORMAL }
    }

    private fun micName(d: AudioDeviceInfo?): String = when (d?.type) {
        null -> "phone"
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> "phone"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET ->
            "earbuds" + (d.productName?.toString()?.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: "")
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET -> "wired headset"
        else -> "phone"
    }

    private fun startMode(m: Mode, visitId: Long) {
        mode = m
        modeWorked = false
        errorsInARow = 0
        if (m.ownAudio) {
            if (capture == null) {
                val headset = routeToHeadset()
                val c = Capture.open(audioFile(visitId), headset)
                if (c == null) {
                    releaseHeadset()
                    fallBack("The microphone couldn't be opened for saving audio.")
                    return
                }
                capture = c
                c.start { level -> _state.update { it.copy(level = level) } }
                // The headset link takes a moment; the mic shown follows wherever Android actually routes it.
                c.onRouting(main) { d -> _state.update { it.copy(mic = micName(d)) } }
            }
        } else {
            stopCapture()   // the recognizer opens the microphone itself
        }
        _state.update { it.copy(mode = m) }
        newRecognizer(m)
        listen()
    }

    private fun fallBack(reason: String) {
        val m = mode
        val next = m?.let { nextMode(it) }
        val visitId = _state.value.visitId
        if (next == null || visitId == null) {
            finish("$reason Speech couldn't start, but typing still works.")
            return
        }
        _state.update { it.copy(message = "$reason Switched to ${next.label.substringBefore(" ·")}.") }
        startMode(next, visitId)
    }

    private fun newRecognizer(m: Mode) {
        recognizer?.let { runCatching { it.destroy() } }
        listening = false
        val id = ++sessionId
        val r = if (m == Mode.ON_DEVICE && Build.VERSION.SDK_INT >= 31) {
            SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        } else {
            SpeechRecognizer.createSpeechRecognizer(context)
        }
        r.setRecognitionListener(Listener(id))
        recognizer = r
    }

    // ---------------- Listening ----------------

    private fun listen() {
        val r = recognizer ?: return
        val m = mode ?: return
        closePipe()
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            if (Build.VERSION.SDK_INT >= 33 && biasing.isNotEmpty()) {
                putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, biasing)
            }
        }
        val c = capture
        if (m.ownAudio && c != null && Build.VERSION.SDK_INT >= 33) {
            val pipe = try {
                ParcelFileDescriptor.createPipe()
            } catch (e: IOException) {
                fallBack("The audio couldn't be passed to the recognizer.")
                return
            }
            readEnd = pipe[0]
            c.attach(ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]))
            intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, pipe[0])
            intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
            intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, Capture.RATE)
            // One long session that reports a result at each pause, instead of stopping after the first sentence.
            intent.putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
        }
        try {
            listening = true
            r.startListening(intent)
        } catch (e: Exception) {
            onFailure(SpeechRecognizer.ERROR_CLIENT)
        }
    }

    private fun restartSoon(delayMs: Long) {
        val id = sessionId
        main.postDelayed({
            val st = _state.value
            if (id == sessionId && st.active && st.phase != Phase.FINISHING) listen()
        }, delayMs)
    }

    /** One recognition session ended normally. Start the next one, unless the nurse tapped Stop. */
    private fun sessionEnded() {
        closePipe()
        if (_state.value.phase == Phase.FINISHING) {
            finish()
            return
        }
        if (!listening) return
        listening = false
        restartSoon(100)
    }

    private fun onFailure(code: Int) {
        closePipe()
        if (_state.value.phase == Phase.FINISHING) {
            finish()
            return
        }
        if (!listening) return
        listening = false
        val m = mode
        when {
            // Nothing said for a while: just keep listening.
            code == SpeechRecognizer.ERROR_NO_MATCH || code == SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                showLive("")
                restartSoon(100)
            }
            code == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                finish("The microphone permission was turned off.")
            code == SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> {
                m?.let { newRecognizer(it) }
                restartSoon(500)
            }
            // This mode never worked on this phone: try the next one.
            !modeWorked && m != null && nextMode(m) != null ->
                fallBack("${m.label.substringBefore(" ·")} didn't start (${errorName(code)}).")
            ++errorsInARow <= 3 -> {
                m?.let { newRecognizer(it) }
                restartSoon(700)
            }
            else -> finish("Speech recognition stopped (${errorName(code)}). The lines so far are saved.")
        }
    }

    /** A finished piece of speech: add it to the line being built and wait for a pause. */
    private fun emit(results: Bundle?) {
        val text = text(results)
        if (text.isEmpty()) {
            showLive("")
            return
        }
        modeWorked = true
        errorsInARow = 0
        val m = mode ?: return
        val c = capture
        if (pendingParts.isNotEmpty() && pendingCapture !== c) commitPending()   // the recording changed
        val end = c?.positionMs()
        if (pendingParts.isEmpty()) {
            pendingStartMs = if (c != null) segmentStartMs else null
            pendingCapture = c
            pendingMode = m
        }
        if (end != null) {
            segmentStartMs = end
            pendingEndMs = end
        }
        pendingParts.add(text)
        pendingEnds.add(end ?: -1L)
        showLive("")
        _state.update { if (it.phase == Phase.STARTING) it.copy(phase = Phase.LISTENING) else it }
        main.removeCallbacks(commitRunnable)
        if (pendingParts.joinToString(" ").length >= MAX_LINE_CHARS) {
            commitPending()
        } else {
            main.postDelayed(commitRunnable, JOIN_MS)
        }
    }

    /** Shows the line being built plus the words being heard right now. */
    private fun showLive(partial: String) {
        val live = (pendingParts + partial).filter { it.isNotBlank() }.joinToString(" ")
        _state.update { it.copy(partial = live) }
    }

    /** Sends the line built so far to be charted. */
    private fun commitPending() {
        main.removeCallbacks(commitRunnable)
        if (pendingParts.isEmpty()) return
        val text = pendingParts.joinToString(" ").trim().replaceFirstChar { it.uppercase() }
        val visitId = _state.value.visitId
        val m = pendingMode ?: mode
        val c = pendingCapture
        val pieces = if (c != null && pendingEnds.none { it < 0 }) {
            pendingParts.zip(pendingEnds).map { (t, e) -> LineAudio.Piece(t, e) }
        } else null
        val audio = m?.let { LineAudio(it.dbEngine, c?.file?.absolutePath, pendingStartMs, pendingEndMs, pieces) }
        pendingParts.clear()
        pendingEnds.clear()
        pendingStartMs = null
        pendingEndMs = null
        pendingCapture = null
        pendingMode = null
        if (visitId == null || audio == null || text.isEmpty()) return
        c?.let { it.lines++ }
        _state.update { it.copy(lines = it.lines + 1, partial = "") }
        onLine(visitId, text, audio)
    }

    private fun finish(message: String? = null) {
        main.removeCallbacks(finishTimeout)
        commitPending()   // the last words go in before the recording closes
        sessionId++   // ignore anything the old recognizer still sends
        recognizer?.let {
            runCatching { it.cancel() }
            runCatching { it.destroy() }
        }
        recognizer = null
        listening = false
        closePipe()
        stopCapture()
        mode = null
        val visitId = _state.value.visitId
        _state.value = State(visitId = visitId, message = message)
        RecordingService.stop(context)
    }

    private fun stopCapture() {
        commitPending()   // a line from this recording must be counted before an empty recording is deleted
        val c = capture ?: return
        capture = null
        c.stopAndJoin()
        releaseHeadset()
        if (c.lines == 0) c.file.delete()   // nothing was charted from it, so there's nothing to keep
    }

    private fun closePipe() {
        capture?.detach()
        readEnd?.let { runCatching { it.close() } }
        readEnd = null
    }

    companion object {
        /** Quiet this long ends a line. */
        private const val JOIN_MS = 2000L
        /** A line this long is sent even without a pause, so charting keeps up. */
        private const val MAX_LINE_CHARS = 300
    }

    private fun audioFile(visitId: Long): File {
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"))
        return File(File(context.filesDir, "audio"), "visit_${visitId}_$stamp.wav")
    }

    private fun text(b: Bundle?): String =
        b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()

    private fun errorName(code: Int): String = when (code) {
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_NETWORK -> "no network"
        SpeechRecognizer.ERROR_AUDIO -> "audio error"
        SpeechRecognizer.ERROR_SERVER, SpeechRecognizer.ERROR_SERVER_DISCONNECTED -> "speech service error"
        SpeechRecognizer.ERROR_CLIENT -> "recognizer error"
        SpeechRecognizer.ERROR_TOO_MANY_REQUESTS -> "too many requests"
        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> "English not supported"
        SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "English speech model not downloaded"
        else -> "error $code"
    }

    private inner class Listener(private val id: Int) : RecognitionListener {
        private fun live() = id == sessionId

        override fun onReadyForSpeech(params: Bundle?) {
            if (live()) _state.update { if (it.phase == Phase.STARTING) it.copy(phase = Phase.LISTENING) else it }
        }

        override fun onBeginningOfSpeech() {}

        override fun onRmsChanged(rmsdB: Float) {
            // With our own audio the level comes from the recording itself.
            if (live() && mode?.ownAudio == false) _state.update { it.copy(level = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)) }
        }

        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}

        override fun onError(error: Int) {
            if (live()) onFailure(error)
        }

        override fun onResults(results: Bundle?) {
            if (!live()) return
            emit(results)
            sessionEnded()
        }

        override fun onPartialResults(partialResults: Bundle?) {
            if (!live()) return
            val t = text(partialResults)
            if (t.isNotEmpty()) {
                modeWorked = true
                _state.update { if (it.phase == Phase.STARTING) it.copy(phase = Phase.LISTENING) else it }
                showLive(t)
                // Still talking: keep the line open.
                if (pendingParts.isNotEmpty()) {
                    main.removeCallbacks(commitRunnable)
                    main.postDelayed(commitRunnable, JOIN_MS)
                }
            }
        }

        override fun onEvent(eventType: Int, params: Bundle?) {}

        override fun onSegmentResults(segmentResults: Bundle) {
            if (live()) emit(segmentResults)
        }

        override fun onEndOfSegmentedSession() {
            if (live()) sessionEnded()
        }
    }
}

/**
 * The app's own microphone recording: 16 kHz mono 16-bit, written to a WAV file and, through a queue, to whichever
 * pipe the current recognition session reads. Audio captured between sessions (up to 1.5 s) is held and sent to
 * the next one, so words at a session boundary aren't lost. A slow or stopped reader never blocks the recording.
 */
private class Capture private constructor(
    val file: File,
    private val record: AudioRecord,
    private val raf: RandomAccessFile,
) {
    @Volatile private var running = false
    @Volatile private var bytes = 0L
    @Volatile private var out: OutputStream? = null
    /** Lines charted from this recording; a recording with none is deleted. Main thread only. */
    var lines = 0
    private val queue = LinkedBlockingQueue<ByteArray>(QUEUE_MAX)
    private var reader: Thread? = null

    fun positionMs(): Long = bytes * 1000 / (RATE * 2)

    /** Reports the microphone actually recording now, and again whenever Android re-routes it. */
    fun onRouting(handler: android.os.Handler, listener: (AudioDeviceInfo?) -> Unit) {
        listener(record.routedDevice)
        record.addOnRoutingChangedListener(
            android.media.AudioRouting.OnRoutingChangedListener { r -> listener(r.routedDevice) },
            handler,
        )
    }

    fun start(onLevel: (Float) -> Unit) {
        running = true
        record.startRecording()
        reader = Thread({ readLoop(onLevel) }, "visit-audio").apply { isDaemon = true; start() }
        Thread({ writeLoop() }, "visit-audio-pipe").apply { isDaemon = true; start() }
    }

    fun attach(stream: OutputStream) {
        detach()
        out = stream
    }

    fun detach() {
        val o = out
        out = null
        o?.let { runCatching { it.close() } }
    }

    /** Stops recording; the pipe gets the rest of the audio and then end-of-file. */
    fun stop() {
        running = false
    }

    fun stopAndJoin() {
        running = false
        runCatching { reader?.join(1500) }
        detach()
    }

    private fun readLoop(onLevel: (Float) -> Unit) {
        val buf = ByteArray(CHUNK)
        var lastLevelAt = 0L
        try {
            while (running) {
                val n = record.read(buf, 0, buf.size)
                if (n < 0) break
                if (n == 0) continue
                raf.write(buf, 0, n)
                bytes += n
                val chunk = buf.copyOf(n)
                queue.offer(chunk)   // dropped if the reader has fallen 5 s behind
                val now = SystemClock.elapsedRealtime()
                if (now - lastLevelAt >= 100) {
                    lastLevelAt = now
                    onLevel(level(chunk))
                }
            }
        } catch (e: Exception) {
            // Storage full or the microphone was taken away: keep what was recorded.
        } finally {
            running = false
            runCatching { record.stop() }
            record.release()
            finishWav()
            while (!queue.offer(END)) queue.poll()
        }
    }

    private fun writeLoop() {
        val pending = ArrayDeque<ByteArray>()
        while (true) {
            val chunk = try {
                queue.take()
            } catch (e: InterruptedException) {
                return
            }
            val o = out
            if (chunk === END) {
                try {
                    if (o != null) while (pending.isNotEmpty()) o.write(pending.removeFirst())
                } catch (e: IOException) {
                    // The session already ended.
                }
                if (out === o) detach()   // end of file: the recognizer finishes its last line
                return
            }
            if (o == null) {
                pending.addLast(chunk)
                while (pending.size > PENDING_MAX) pending.removeFirst()
                continue
            }
            try {
                while (pending.isNotEmpty()) o.write(pending.removeFirst())
                o.write(chunk)
            } catch (e: IOException) {
                if (out === o) out = null
            }
        }
    }

    private fun finishWav() {
        try {
            val dataLen = bytes
            raf.seek(0)
            raf.write(wavHeader(dataLen))
            raf.close()
        } catch (e: IOException) {
            runCatching { raf.close() }
        }
    }

    companion object {
        const val RATE = 16000
        private const val CHUNK = 3200            // 100 ms
        private const val QUEUE_MAX = 50          // 5 s
        private const val PENDING_MAX = 15        // 1.5 s held between sessions
        private val END = ByteArray(0)

        /** [headset]: a Bluetooth headset input already routed for recording, or null for the phone's mic. */
        fun open(file: File, headset: AudioDeviceInfo? = null): Capture? {
            val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (min <= 0) return null
            // A headset mic is reached through the communication path (as on a call), which also suppresses noise.
            val source = if (headset != null) {
                MediaRecorder.AudioSource.VOICE_COMMUNICATION
            } else {
                MediaRecorder.AudioSource.VOICE_RECOGNITION
            }
            val rec = try {
                AudioRecord(
                    source, RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, RATE * 2),
                )
            } catch (e: SecurityException) {
                return null
            } catch (e: IllegalArgumentException) {
                return null
            }
            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                rec.release()
                return null
            }
            if (headset != null) rec.setPreferredDevice(headset)
            val raf = try {
                file.parentFile?.mkdirs()
                RandomAccessFile(file, "rw").apply {
                    setLength(0)
                    write(ByteArray(44))   // header, filled in when recording ends
                }
            } catch (e: IOException) {
                rec.release()
                return null
            }
            return Capture(file, rec, raf)
        }

        private fun level(chunk: ByteArray): Float {
            var sum = 0.0
            var i = 0
            while (i + 1 < chunk.size) {
                val s = ((chunk[i + 1].toInt() shl 8) or (chunk[i].toInt() and 0xFF)).toShort().toDouble()
                sum += s * s
                i += 2
            }
            val rms = sqrt(sum / maxOf(1, chunk.size / 2))
            return sqrt((rms / 4000.0).coerceIn(0.0, 1.0)).toFloat()
        }

        private fun wavHeader(dataLen: Long): ByteArray {
            val h = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            h.put("RIFF".toByteArray()).putInt((36 + dataLen).toInt()).put("WAVE".toByteArray())
            h.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(RATE).putInt(RATE * 2)
                .putShort(2).putShort(16)
            h.put("data".toByteArray()).putInt(dataLen.toInt())
            return h.array()
        }
    }
}
