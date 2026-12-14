// SPDX-License-Identifier: Apache-2.0
package app.distillery.stt.speech

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognizerIntent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import app.distillery.stt.DistilleryApplication
import app.distillery.stt.R
import app.distillery.stt.service.RecognitionRequest
import app.distillery.stt.ui.theme.DistilleryTheme

/**
 * Voice input for apps and keyboards that use the
 * [RecognizerIntent.ACTION_RECOGNIZE_SPEECH] activity instead of
 * `SpeechRecognizer`. Reached with `startActivityForResult`; the text comes
 * back in [RecognizerIntent.EXTRA_RESULTS].
 *
 * Distillery records here as itself, in its own window, so nothing has to be
 * granted to the app that asked. Apps that use `SpeechRecognizer` still reach
 * [app.distillery.stt.service.DistilleryRecognitionService]: the system starts
 * that one without a window.
 *
 * The app may send the usual extras: EXTRA_PROMPT, EXTRA_LANGUAGE,
 * EXTRA_LANGUAGE_MODEL (a web search drops the closing period) and the
 * silence-length extras. Results are final only; there are no partial results
 * across an activity result, as Android defines it.
 */
class RecognizeSpeechActivity : ComponentActivity() {

    private var ui by mutableStateOf(VoiceDialogUi())
    private var session: DictationSession? = null
    private var request: RecognitionRequest? = null
    private var started = false

    /**
     * The microphone permission prompt is up. On some phones it covers this window fully,
     * which stops it; that is not the user leaving, so the request stays open.
     */
    private var askingForMic = false

    private val askForMic = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        askingForMic = false
        if (granted) {
            startListening()
        } else {
            showFailure("Microphone not allowed", "Allow the microphone for Distillery, then try voice input again.")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = ui.copy(prompt = intent?.getStringExtra(RecognizerIntent.EXTRA_PROMPT))
        setContent {
            DistilleryTheme {
                VoiceDialog(
                    ui = ui,
                    onDone = { session?.finish() },
                    onCancel = { cancelled() },
                )
            }
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            startListening()
        } else {
            askingForMic = true
            askForMic.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    override fun onStop() {
        super.onStop()
        // The caller is waiting for a result; give it one if the user left.
        if (!isFinishing && !askingForMic) {
            session?.cancel()
            session = null
            setResult(RESULT_CANCELED)
            finish()
        }
    }

    override fun onDestroy() {
        session?.cancel()
        session = null
        super.onDestroy()
    }

    // ---------------------------------------------------------------- session

    private fun startListening() {
        if (started) return
        started = true
        val app = application as DistilleryApplication
        val parsed = RecognitionRequest.from(intent ?: Intent(), app.settings)
        request = parsed

        if (!parsed.isEnglish) {
            showFailure("Language not supported", "Distillery recognizes English. The app asked for ${parsed.language}.")
            return
        }
        val model = app.modelStore.resolveModel(app.settings.chosenModel)
        if (model == null) {
            showFailure("No speech model", "Download a speech model in Distillery, then try voice input again.")
            return
        }

        ui = ui.copy(listening = true)
        session = DictationSession(
            context = applicationContext,
            engine = app.engine,
            model = model,
            request = parsed,
            listener = object : DictationSession.Listener {
                override fun onPartial(text: String) = onMain { ui = ui.copy(partial = masked(text)) }

                override fun onResult(text: String) = onMain { succeed(text) }

                override fun onFailure(summary: String, detail: String) = onMain { showFailure(summary, detail) }
            },
        ).also { it.start() }
    }

    private fun succeed(text: String) {
        session = null
        setResult(
            RESULT_OK,
            Intent().putStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS, arrayListOf(masked(text))),
        )
        finish()
    }

    /** [text] with offensive words masked when the app asked for that (the live words too). */
    private fun masked(text: String): String = if (request?.maskOffensive == true) {
        (application as DistilleryApplication).offensiveWords.mask(text)
    } else {
        text
    }

    private fun showFailure(summary: String, detail: String) {
        session = null
        ui = ui.copy(listening = false, message = summary, detail = detail)
    }

    private fun cancelled() {
        session?.cancel()
        session = null
        setResult(RESULT_CANCELED)
        finish()
    }

    private fun onMain(block: () -> Unit) = runOnUiThread(block)
}

/** What the dialog shows. */
private data class VoiceDialogUi(
    val listening: Boolean = false,
    val partial: String = "",
    val prompt: String? = null,
    val message: String? = null,
    val detail: String? = null,
)

@Composable
private fun VoiceDialog(ui: VoiceDialogUi, onDone: () -> Unit, onCancel: () -> Unit) {
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.45f)),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceBright,
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
        ) {
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(painterResource(R.drawable.ic_mic), contentDescription = null)
                    Text(
                        if (ui.listening) "Listening…" else "Voice input",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.padding(start = 12.dp),
                    )
                }
                ui.prompt?.takeIf { it.isNotBlank() }?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium)
                }
                val text = ui.partial.ifEmpty { if (ui.listening) "Speak now." else "" }
                Text(
                    text,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                )
                ui.message?.let { message ->
                    Text(message, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.error)
                    ui.detail?.let { detail -> Text(detail, style = MaterialTheme.typography.bodySmall) }
                }
                Row(
                    horizontalArrangement = Arrangement.End,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    TextButton(onClick = onCancel) { Text("Cancel") }
                    if (ui.listening) {
                        Button(onClick = onDone, modifier = Modifier.padding(start = 8.dp)) { Text("Done") }
                    }
                }
            }
        }
    }
}
