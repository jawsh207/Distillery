// SPDX-License-Identifier: Apache-2.0
package app.distillery.stt.speech

import ai.moonshine.voice.Transcriber
import ai.moonshine.voice.TranscriptEvent
import ai.moonshine.voice.TranscriptLine
import android.Manifest
import android.content.Context
import android.util.Log
import androidx.annotation.RequiresPermission
import app.distillery.stt.engine.Diagnostics
import app.distillery.stt.engine.SpeechEngine
import app.distillery.stt.engine.SttModel
import app.distillery.stt.service.AudioFrame
import app.distillery.stt.service.AudioInput
import app.distillery.stt.service.AudioInputException
import app.distillery.stt.service.Endpointer
import app.distillery.stt.service.MicrophoneInput
import app.distillery.stt.service.RecognitionRequest
import app.distillery.stt.service.TranscriptBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.Consumer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * One recording for the `RECOGNIZE_SPEECH` dialog: opens the microphone as
 * Distillery itself, streams Moonshine's text to [listener], and ends on a
 * pause, on [finish], or on [cancel].
 *
 * This is the activity counterpart of the bound service's
 * [app.distillery.stt.service.RecognitionSession]: the same engine, the same
 * endpointer, no caller attribution, because the app that asked is not
 * recording — Distillery is, in its own window.
 *
 * Callbacks come from the session's own threads; the activity moves them to
 * the main thread.
 */
internal class DictationSession @RequiresPermission(Manifest.permission.RECORD_AUDIO) constructor(
    private val context: Context,
    private val engine: SpeechEngine,
    private val model: SttModel,
    private val request: RecognitionRequest,
    private val listener: Listener,
) {
    /** What the dialog hears back from the session. */
    interface Listener {
        /** The words recognized so far, replaced as Moonshine refines them. */
        fun onPartial(text: String)

        /** The finished text; the session is over. */
        fun onResult(text: String)

        /** The session failed; the text says why. */
        fun onFailure(summary: String, detail: String)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineName("distillery-dialog"))

    /** No more audio should be read (finish, endpoint, or end of session). */
    private val stopRequested = AtomicBoolean(false)

    /** A terminal callback was sent, or the session was cancelled. */
    private val finished = AtomicBoolean(false)

    @Volatile
    private var input: AudioInput? = null

    fun start() {
        scope.launch { run() }
    }

    /** The user pressed Done: recognize what was heard and end. */
    fun finish() {
        stopRequested.set(true)
        input?.interrupt()
    }

    /** The dialog was dismissed: stop without a result. */
    fun cancel() {
        finished.set(true)
        stopRequested.set(true)
        input?.interrupt()
        scope.cancel()
    }

    // ---------------------------------------------------------------- audio

    private suspend fun run() {
        val source = try {
            withContext(Dispatchers.IO) { MicrophoneInput(context) }
        } catch (e: SecurityException) {
            Log.w(TAG, "No permission to record", e)
            fail("Microphone not allowed", Diagnostics.describe(e))
            return
        } catch (e: AudioInputException) {
            Log.w(TAG, "Microphone unavailable", e)
            fail("Couldn't open the microphone", Diagnostics.describe(e))
            return
        }
        input = source
        if (finished.get()) {
            source.close()
            return
        }

        val audio = Channel<AudioFrame>(Channel.UNLIMITED)
        val reader = scope.launch(Dispatchers.IO) { readAudio(source, audio) }
        try {
            withContext(engine.dispatcher) { recognize(audio) }
        } finally {
            stopRequested.set(true)
            source.interrupt()
            // Unblocks a reader waiting for queue space after an early stop.
            audio.cancel()
            reader.join()
        }
    }

    private suspend fun readAudio(source: AudioInput, audio: Channel<AudioFrame>) {
        var failure: Throwable? = null
        try {
            while (scope.isActive && !stopRequested.get()) {
                val frame = source.read() ?: break
                if (frame.samples.isEmpty() || frame.sampleRate <= 0) continue
                audio.send(frame)
            }
        } catch (e: AudioInputException) {
            Log.w(TAG, "Audio read failed", e)
            failure = e
        } finally {
            source.close()
            audio.close(failure)
        }
    }

    // ---------------------------------------------------------- recognition

    /** Runs on the engine thread, the only thread that touches Moonshine. */
    private suspend fun recognize(audio: ReceiveChannel<AudioFrame>) {
        val transcriber: Transcriber = try {
            engine.acquire(model)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // Throwable, not Exception: a missing native library or running out
            // of memory must fail the request, not the process.
            Log.e(TAG, "Couldn't load ${model.id}", e)
            fail("Couldn't load the ${model.displayName} model", Diagnostics.describe(e))
            return
        }

        val endpointer = Endpointer(
            pauseToStopMs = request.pauseToStopMs,
            noSpeechTimeoutMs = request.noSpeechTimeoutMs,
            minimumLengthMs = request.minimumLengthMs,
            maxDurationMs = request.maxDurationMs,
        )
        val transcript = TranscriptBuffer()
        var lastPartial = ""

        val events = Consumer<TranscriptEvent> { event ->
            val line: TranscriptLine = when (event) {
                is TranscriptEvent.LineStarted -> event.line
                is TranscriptEvent.LineUpdated -> event.line
                is TranscriptEvent.LineTextChanged -> event.line
                is TranscriptEvent.LineCompleted -> event.line
                else -> return@Consumer
            }
            val started = event is TranscriptEvent.LineStarted
            val completed = event is TranscriptEvent.LineCompleted
            transcript.update(line.id, line.text, line.isComplete || completed)
            if (started) endpointer.onLineStarted(line.id)
            if (completed) endpointer.onLineCompleted(line.id)
            val text = request.punctuation.partial(transcript.fullText())
            if (text.isNotEmpty() && text != lastPartial) {
                lastPartial = text
                if (!finished.get()) listener.onPartial(text)
            }
        }

        transcriber.addListener(events)
        try {
            transcriber.start()

            var audioUs = 0L
            var noSpeech = false
            loop@ for (frame in audio) {
                if (finished.get()) return
                // Moonshine resamples to 16 kHz itself (8 kHz phone audio is fine).
                transcriber.addAudio(frame.samples, frame.sampleRate)

                val beforeMs = audioUs / 1000
                audioUs += frame.samples.size * 1_000_000L / frame.sampleRate
                endpointer.onAudio(audioUs / 1000 - beforeMs)

                when (endpointer.decide()) {
                    Endpointer.Decision.CONTINUE -> Unit
                    Endpointer.Decision.END_OF_SPEECH -> break@loop
                    Endpointer.Decision.NO_SPEECH_TIMEOUT -> {
                        noSpeech = true
                        break@loop
                    }
                }
            }

            stopRequested.set(true)
            input?.interrupt()
            if (noSpeech) {
                fail("No speech heard", "Try again and speak after the dialog opens.")
                return
            }

            // Moonshine finishes the open phrase on stop(); its LineCompleted
            // events arrive through the listener before this returns.
            transcriber.stop()

            val text = request.punctuation.final(transcript.fullText())
            when {
                text.isEmpty() -> fail("Didn't catch that", "Try again and speak clearly.")
                else -> succeed(text)
            }
        } catch (e: AudioInputException) {
            fail("Microphone failed", Diagnostics.describe(e))
        } catch (e: CancellationException) {
            throw e
        } catch (e: RuntimeException) {
            Log.e(TAG, "Recognition failed", e)
            fail("Recognition failed", Diagnostics.describe(e))
        } finally {
            transcriber.removeListener(events)
            engine.releaseLater()
        }
    }

    // ------------------------------------------------------------ callbacks

    private fun succeed(text: String) {
        if (!finished.compareAndSet(false, true)) return
        stopRequested.set(true)
        input?.interrupt()
        listener.onResult(text)
    }

    private fun fail(summary: String, detail: String) {
        if (!finished.compareAndSet(false, true)) return
        stopRequested.set(true)
        input?.interrupt()
        Diagnostics.report(summary, detail)
        listener.onFailure(summary, detail)
    }

    private companion object {
        const val TAG = "DistilleryDialog"
    }
}
