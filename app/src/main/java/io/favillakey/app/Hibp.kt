// Hibp.kt - the Have I Been Pwned range lookup for the breach check. The KEY
// asks for a 5-hex-digit prefix; this fetches that k-anonymity bucket over
// HTTPS and hands back the suffixes seen at least once. The range itself is
// never logged: it would name the password's bucket.
package io.favillakey.app

import io.favillakey.protocol.AppChannel
import io.favillakey.protocol.KeyFailure
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

object Hibp {
    /** The suffixes for one 5-hex-digit prefix, or a KeyFailure if the range
     *  could not be fetched or came back too short to be trusted. */
    suspend fun range(prefix: String): List<String> = withContext(Dispatchers.IO) {
        val c = URL("https://api.pwnedpasswords.com/range/$prefix").openConnection() as HttpURLConnection
        try {
            c.requestMethod = "GET"
            c.connectTimeout = 8000
            c.readTimeout = 15000
            c.useCaches = false
            c.setRequestProperty("Add-Padding", "true")
            c.setRequestProperty("User-Agent", "Favilla Android")
            val status = c.responseCode
            val text = (if (status >= 400) c.errorStream else c.inputStream)?.use { String(it.readBytes(), Charsets.US_ASCII) } ?: ""
            val (suffixes, lines) = AppChannel.parseHibp(text)
            KeyClient.log("breach range: HTTP $status, ${text.length} bytes, $lines lines, ${suffixes.size} kept")
            if (status != 200 || suffixes.size < AppChannel.HEALTH_MIN) throw KeyFailure(AppChannel.hibpUnreached)
            suffixes
        } catch (e: KeyFailure) {
            throw e
        } catch (e: Exception) {
            KeyClient.log("breach range: no answer (${e.javaClass.simpleName})")
            throw KeyFailure(AppChannel.hibpUnreached)
        } finally {
            c.disconnect()
        }
    }
}
