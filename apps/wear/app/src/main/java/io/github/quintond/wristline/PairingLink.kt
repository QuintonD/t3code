package io.github.quintond.wristline

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Where to pair, and the one-time [code] if the link carries it. */
internal class PairingLink private constructor(val address: HttpUrl, val code: String?) {
  companion object {
    /** The link that opens the T3 Code apps has the pairing link inside. */
    private val APP_LINK = Regex("^\\s*t3code(-[a-z]+)?://pair/?(?=\\?)")

    /**
     * Like `readPairingAppLink` and `resolveRemotePairingTarget` in packages/shared/src/remote.ts,
     * for http and https.
     */
    fun read(text: String): PairingLink? = if (APP_LINK.containsMatchIn(text)) {
      addressOf(APP_LINK.replace(text, "https://pair/"))?.filled("pairingUrl")?.let(::readLink)
    } else {
      readLink(text)
    }

    private fun readLink(text: String): PairingLink? = addressOf(text)?.let { link ->
      val hash = link.newBuilder().encodedQuery(link.encodedFragment).build()
      val code = listOf(hash, link).firstNotNullOfOrNull { it.filled("token") }
      // A link to the T3 Code website names the computer in its query.
      val host = link.filled("host")
      val address = if (code == null || host == null) link else addressOf(host)
      address?.let { PairingLink(it, code) }
    }

    private fun addressOf(text: String): HttpUrl? {
      val typed = text.trim()
      return (if ("://" in typed) typed else "https://$typed").toHttpUrlOrNull()
    }

    private fun HttpUrl.filled(name: String) =
      queryParameter(name)?.trim()?.takeIf { it.isNotEmpty() }
  }
}
