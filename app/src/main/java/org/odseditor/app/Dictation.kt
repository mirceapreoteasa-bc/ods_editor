package org.odseditor.app

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog

/**
 * Record: the phone's speech recognizer turns speech into text, which goes in at the cursor of
 * the open edit box ([insert]). It keeps listening after each sentence until Done, so a longer
 * piece can be spoken in one go; a pause only starts the next round.
 * [before] gives the text before the cursor, to put a space and a capital letter where needed.
 */
class Dictation(
    private val a: Activity,
    private val before: () -> String?,
    private val insert: (String) -> Boolean,
    private val onEnd: (words: Int) -> Unit,
) {
    private var rec: SpeechRecognizer? = null
    private var dialog: AlertDialog? = null
    private lateinit var state: TextView
    private lateinit var heard: TextView
    private var open = false
    private var words = 0
    /** When words last came (or listening started); a long silence ends Record. */
    private var lastWords = 0L

    val active get() = open

    fun start() {
        if (!SpeechRecognizer.isRecognitionAvailable(a)) {
            Ui.message(a, "Record", "This phone has no speech recognizer. Install or turn on Google's speech services (or another voice-typing app) and try again.")
            return
        }
        val pad = Ui.dp(a, 16f).toInt()
        state = TextView(a).apply { textSize = 18f; setTypeface(typeface, android.graphics.Typeface.BOLD) }
        heard = TextView(a).apply { textSize = 16f; minLines = 3; setPadding(0, pad / 2, 0, 0) }
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.START
            setPadding(pad, pad / 2, pad, 0)
            addView(state); addView(heard)
        }
        dialog = AlertDialog.Builder(a).setTitle("Record")
            .setView(box)
            .setCancelable(false)
            .setPositiveButton("Done") { _, _ -> finish() }
            .create().also {
                it.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                it.show()
            }
        rec = SpeechRecognizer.createSpeechRecognizer(a).apply { setRecognitionListener(listener) }
        open = true
        lastWords = android.os.SystemClock.elapsedRealtime()
        listen()
    }

    /** Stops listening; what was already inserted stays (Undo takes it back). */
    fun finish() {
        if (!open) return
        open = false
        rec?.run { runCatching { cancel() }; destroy() }
        rec = null
        dialog?.dismiss(); dialog = null
        onEnd(words)
    }

    private fun listen() {
        if (!open) return
        state.text = "Listening… speak now"
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, a.packageName)
        }
        runCatching { rec?.startListening(i) }.onFailure { fail("Could not start the recognizer: ${it.message}") }
    }

    private fun fail(msg: String) {
        finish()
        Ui.message(a, "Record stopped", msg)
    }

    private fun place(text: String) {
        var s = text.trim()
        if (s.isEmpty()) return
        val prev = before() ?: ""
        val tail = prev.trimEnd()
        if (tail.isEmpty() || tail.last() in ".!?") s = s.replaceFirstChar { it.uppercaseChar() }
        if (prev.isNotEmpty() && !prev.last().isWhitespace()) s = " $s"
        if (insert(s)) words += s.trim().split(Regex("\\s+")).size
        else fail("The edit box closed. Tap in a paragraph and press Record again.")
    }

    private companion object { const val QUIET_MS = 30_000L }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) { if (open) state.text = "Listening… speak now" }
        override fun onBeginningOfSpeech() { if (open) state.text = "Hearing you…" }
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() { if (open) state.text = "Writing it down…" }
        override fun onEvent(eventType: Int, params: Bundle?) {}

        override fun onPartialResults(partial: Bundle?) {
            if (!open) return
            partial?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let { heard.text = it }
        }

        override fun onResults(results: Bundle?) {
            if (!open) return
            val t = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
            if (!t.isNullOrBlank()) { lastWords = android.os.SystemClock.elapsedRealtime(); place(t); heard.text = "" }
            listen()
        }

        override fun onError(error: Int) {
            if (!open) return
            when (error) {
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                    // silence: keep listening, but not for ever (some recognizers give up at once, so count time)
                    if (android.os.SystemClock.elapsedRealtime() - lastWords > QUIET_MS) { finish(); Ui.message(a, "Record", "Stopped after half a minute of silence. Press Record again to go on.") }
                    else heard.postDelayed({ listen() }, 300)
                }
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> { rec?.cancel(); heard.postDelayed({ listen() }, 500) }
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> fail("The app may not use the microphone. Allow it in the phone's settings (Apps → ods_editor → Permissions).")
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER ->
                    fail("The speech recognizer needs the internet (or its offline language pack). Check the connection and try again.")
                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
                    fail("The phone's language is not available for speech. Download it in the phone's voice-typing settings.")
                else -> fail("The speech recognizer stopped (error $error).")
            }
        }
    }
}
