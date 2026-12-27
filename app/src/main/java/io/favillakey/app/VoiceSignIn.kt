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
    const val OFF_DEVICE = "This phone has no on-device speech service that Favilla can use. Favilla never sends your voice to a server, so voice sign-in isn't available on it."

    /** Android System Intelligence: the on-device speech service on Pixels. */
    const val SYSTEM_INTELLIGENCE = "com.google.android.as"

    /** One speech service on the phone, as the app's log gives it. Nothing that was said. */
    class Service(val component: android.content.ComponentName, val version: String, val enabled: Boolean, val internet: Boolean) {
        val line: String get() = "speech service ${component.packageName} version $version, ${if (enabled) "enabled" else "turned off"}, ${if (internet) "holds INTERNET" else "no INTERNET permission"}"
    }

    /** Every speech service the phone has (the manifest's <queries> lets the app see them). */
    fun services(ctx: Context): List<Service> = try {
        val pm = ctx.packageManager
        pm.queryIntentServices(Intent("android.speech.RecognitionService"), 0).mapNotNull { r ->
            val si = r.serviceInfo ?: return@mapNotNull null
            val version = try { pm.getPackageInfo(si.packageName, 0).versionName ?: "?" } catch (e: Exception) { "?" }
            val internet = pm.checkPermission(android.Manifest.permission.INTERNET, si.packageName) == android.content.pm.PackageManager.PERMISSION_GRANTED
            Service(android.content.ComponentName(si.packageName, si.name), version, si.enabled && si.applicationInfo.enabled, internet)
        }
    } catch (e: Exception) { emptyList() }

    /** How the phone can listen without the voice leaving it. */
    sealed class Way {
        /** Android names an on-device speech service. */
        object OnDevice : Way()
        /** Android's call says no, but Android System Intelligence is there, enabled, and holds no INTERNET
         *  permission, so it cannot send the voice anywhere: asked for by name (firmware issue #166). */
        class Named(val component: android.content.ComponentName) : Way()
        object None : Way()
    }

    /** Never a service that holds INTERNET, whatever its offline setting says. The call says nothing about languages. */
    fun way(ctx: Context): Way {
        val onDevice = try { SpeechRecognizer.isOnDeviceRecognitionAvailable(ctx) } catch (e: Exception) { false }
        if (onDevice) return Way.OnDevice
        val asi = services(ctx).firstOrNull { it.component.packageName == SYSTEM_INTELLIGENCE && it.enabled && !it.internet }
        return if (asi != null) Way.Named(asi.component) else Way.None
    }

    /** For the app's log when Android's call is false: the Android version and each speech service found. */
    fun report(ctx: Context): List<String> {
        val all = services(ctx)
        return listOf("voice: Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT}) says no on-device speech service; ${all.size} speech service${if (all.size == 1) "" else "s"} found") +
            all.map { "voice: " + it.line }
    }

    private fun recognizer(ctx: Context, way: Way): SpeechRecognizer = when (way) {
        is Way.Named -> SpeechRecognizer.createSpeechRecognizer(ctx, way.component)
        else -> SpeechRecognizer.createOnDeviceSpeechRecognizer(ctx)
    }

    open class VoiceFailure(val text: String) : Exception(text)
    /** No voice model on the phone that fits, but this language's can be fetched (firmware issue #166). */
    class NeedsModel(val tag: String) : VoiceFailure(
        "This phone has no on-device voice model for ${name(tag)} yet. Favilla never sends your voice to a server, so it needs one on the phone.")

    fun name(tag: String): String = try { java.util.Locale.forLanguageTag(tag.replace('_', '-')).let { it.getDisplayName(java.util.Locale.ENGLISH).ifEmpty { tag } } } catch (e: Exception) { tag }

    private fun intent(tag: String?) = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        if (tag != null) putExtra(RecognizerIntent.EXTRA_LANGUAGE, tag.replace('_', '-'))
    }

    /** What the phone's recogniser has: the plan, or null when it will not say (then the phone's language is tried). */
    private suspend fun plan(ctx: Context, recognizer: SpeechRecognizer): io.favillakey.protocol.VoiceLanguage.Plan? =
        kotlinx.coroutines.withTimeoutOrNull(4000) {
            suspendCancellableCoroutine { cont ->
                try {
                    recognizer.checkRecognitionSupport(intent(null), ctx.mainExecutor, object : android.speech.RecognitionSupportCallback {
                        override fun onSupportResult(s: android.speech.RecognitionSupport) {
                            if (cont.isActive) cont.resume(io.favillakey.protocol.VoiceLanguage.plan(
                                java.util.Locale.getDefault().toLanguageTag(), s.installedOnDeviceLanguages, s.supportedOnDeviceLanguages + s.pendingOnDeviceLanguages))
                        }
                        override fun onError(error: Int) { if (cont.isActive) cont.resume(null) }
                    })
                } catch (e: Exception) { if (cont.isActive) cont.resume(null) }
            }
        }

    /** Listen once and return the recognised phrase, on the device only. Must be
     *  called with the RECORD_AUDIO permission already granted. `log` gets one line
     *  per step (the language asked for and any error number; never what was said). */
    suspend fun listen(ctx: Context, log: (String) -> Unit = {}): String = withContext(Dispatchers.Main) {
        val way = way(ctx)
        if (way !is Way.OnDevice) for (l in report(ctx)) log(l)
        if (way is Way.None) throw VoiceFailure(OFF_DEVICE)
        if (way is Way.Named) log("voice: trying ${way.component.packageName} by name (enabled, no INTERNET permission)")
        val recognizer = recognizer(ctx, way)
        try {
            val tag: String? = when (val p = plan(ctx, recognizer)) {
                is io.favillakey.protocol.VoiceLanguage.Plan.Listen -> p.tag
                is io.favillakey.protocol.VoiceLanguage.Plan.Fetch -> throw NeedsModel(p.tag)
                io.favillakey.protocol.VoiceLanguage.Plan.None -> throw VoiceFailure(OFF_DEVICE)
                null -> null
            }
            log("voice: asking for " + (tag ?: "the phone's language (the recogniser did not say what it has)"))
            try { once(recognizer, tag) }
            catch (e: LanguageFailure) {
                // The language asked for is not there after all: en-US once, as the iPhone app falls back.
                log("voice: error ${e.code}; trying ${io.favillakey.protocol.VoiceLanguage.FALLBACK}")
                if (tag != null && tag.replace('_', '-').equals(io.favillakey.protocol.VoiceLanguage.FALLBACK, true)) throw VoiceFailure(e.text)
                try { once(recognizer, io.favillakey.protocol.VoiceLanguage.FALLBACK) }
                catch (e2: LanguageFailure) { log("voice: error ${e2.code}"); throw NeedsModel(tag ?: java.util.Locale.getDefault().toLanguageTag()) }
            }
        } finally {
            recognizer.destroy()
        }
    }

    private class LanguageFailure(val code: Int, text: String) : VoiceFailure(text)

    private suspend fun once(recognizer: SpeechRecognizer, tag: String?): String = suspendCancellableCoroutine { cont ->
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
                val why = io.favillakey.protocol.VoiceLanguage.words(error) ?: "Voice sign-in couldn't start (error $error)."
                cont.resumeWithException(if (error == 12 || error == 13) LanguageFailure(error, why) else VoiceFailure(why))
            }
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        cont.invokeOnCancellation { recognizer.cancel() }
        recognizer.startListening(intent(tag))
    }

    /**
     * The owner's tap: ask the phone to fetch the on-device voice model for a language. The phone's own speech
     * service does the download; Favilla sends nothing. `say` gets the progress in plain words; true when it is in.
     */
    suspend fun fetchModel(ctx: Context, tag: String, say: (String) -> Unit): Boolean = withContext(Dispatchers.Main) {
        val way = way(ctx)
        if (way is Way.None) { say(OFF_DEVICE); return@withContext false }
        val recognizer = recognizer(ctx, way)
        try {
            kotlinx.coroutines.withTimeoutOrNull(300_000) {
                suspendCancellableCoroutine<Boolean> { cont ->
                    try {
                        recognizer.triggerModelDownload(intent(tag), ctx.mainExecutor, object : android.speech.ModelDownloadListener {
                            override fun onProgress(completedPercent: Int) { say("Fetching the voice model: $completedPercent%") }
                            override fun onSuccess() { say("The voice model is on the phone. Tap the mic again."); if (cont.isActive) cont.resume(true) }
                            override fun onScheduled() { say("The phone will fetch the voice model when it can (it may wait for Wi-Fi). Try the mic again later."); if (cont.isActive) cont.resume(false) }
                            override fun onError(error: Int) { say(io.favillakey.protocol.VoiceLanguage.words(error) ?: "The phone couldn't fetch the voice model (error $error). It can also be added in the phone's Settings > System > Languages > Speech > On-device recognition."); if (cont.isActive) cont.resume(false) }
                        })
                    } catch (e: Exception) { say("The phone couldn't start fetching the voice model."); if (cont.isActive) cont.resume(false) }
                }
            } ?: run { say("The voice model is still downloading. Try the mic again later."); false }
        } finally {
            recognizer.destroy()
        }
    }
}
