// VoiceSignIn.kt - voice sign-in (KEY 11gk, issue #90). The phone recognises
// the spoken name on the device and sends only that name to the KEY
// (TYPE_LOGIN), which finds the login and types it on the computer. Favilla
// never sends your voice to a server, so this uses the on-device recogniser
// only; if the phone has none for its language, voice sign-in isn't offered.
package io.favillakey.app

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

object VoiceSignIn {
    const val OFF_DEVICE = "This phone can't recognise speech on the device for its current language. Favilla never sends your voice to a server, so voice sign-in isn't available. Adding an on-device voice model in the phone's language (Settings > System > Languages, or the Google app's voice settings) may add it."

    class VoiceFailure(val text: String) : Exception(text)

    /** Listen once and return the recognised phrase, on the device only. Must be
     *  called with the RECORD_AUDIO permission already granted. */
    suspend fun listen(ctx: Context): String = withContext(Dispatchers.Main) {
        if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(ctx)) throw VoiceFailure(OFF_DEVICE)
        val recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(ctx)
        try {
            suspendCancellableCoroutine { cont ->
                recognizer.setRecognitionListener(object : RecognitionListener {
                    override fun onResults(results: Bundle) {
                        val best = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
                        if (cont.isActive) {
                            if (best.isEmpty()) cont.resumeWithException(VoiceFailure("Nothing was heard. Try again."))
                            else cont.resume(best)
                        }
                    }
                    override fun onError(error: Int) {
                        if (!cont.isActive) return
                        val why = when (error) {
                            SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Nothing was heard. Try again."
                            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "The microphone isn't allowed. Turn it on for Favilla in the phone's settings."
                            else -> "Voice sign-in couldn't start (error $error)."
                        }
                        cont.resumeWithException(VoiceFailure(why))
                    }
                    override fun onReadyForSpeech(params: Bundle?) {}
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {}
                    override fun onPartialResults(partialResults: Bundle?) {}
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                }
                cont.invokeOnCancellation { recognizer.cancel() }
                recognizer.startListening(intent)
            }
        } finally {
            recognizer.destroy()
        }
    }
}
