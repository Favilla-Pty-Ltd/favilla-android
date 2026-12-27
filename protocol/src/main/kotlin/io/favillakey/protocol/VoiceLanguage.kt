// VoiceLanguage.kt - which language the on-device recogniser is asked for
// (firmware issue #166). The phone's own language if its model is on the
// phone, else en-US as the iPhone app falls back, else an offer to fetch one.
package io.favillakey.protocol

object VoiceLanguage {
    const val FALLBACK = "en-US"

    sealed class Plan {
        /** Listen in this language: its model is on the phone. */
        data class Listen(val tag: String) : Plan()
        /** No usable model on the phone, but this one can be fetched. */
        data class Fetch(val tag: String) : Plan()
        /** The phone's recogniser has nothing for the phone's language or for en-US. */
        object None : Plan()
    }

    private fun norm(t: String) = t.replace('_', '-').lowercase()
    private fun find(tag: String, among: List<String>): String? =
        among.firstOrNull { norm(it) == norm(tag) }

    /** `phone` is the phone's language tag; the lists are what the recogniser reports. */
    fun plan(phone: String, installed: List<String>, fetchable: List<String>): Plan {
        find(phone, installed)?.let { return Plan.Listen(it) }
        find(FALLBACK, installed)?.let { return Plan.Listen(it) }
        // Same language, another region (en-GB on an en-AU phone), already on the phone.
        val lang = norm(phone).substringBefore('-')
        installed.firstOrNull { norm(it).substringBefore('-') == lang }?.let { return Plan.Listen(it) }
        find(phone, fetchable)?.let { return Plan.Fetch(it) }
        find(FALLBACK, fetchable)?.let { return Plan.Fetch(it) }
        return Plan.None
    }

    /** The recogniser's error numbers the owner can act on, in plain words; null for the rest. 12 and 13 are the language ones. */
    fun words(error: Int): String? = when (error) {
        12 -> "The phone's speech recogniser doesn't have this language on the device."
        13 -> "The voice model for this language isn't on the phone yet. If it is downloading, try again when it has finished."
        9 -> "The microphone isn't allowed. Turn it on for Favilla in the phone's settings."
        6, 7 -> "Nothing was heard. Try again."
        8 -> "The phone's speech recogniser is busy. Try again in a moment."
        11 -> "The phone's speech recogniser stopped. Try again."
        10 -> "Too many tries in a row. Wait a moment and try again."
        3 -> "The microphone couldn't be used. Another app may be recording."
        1, 2, 4 -> "The phone's speech recogniser tried to use a server. Favilla only listens on the device, so nothing was sent."
        else -> null
    }
}
