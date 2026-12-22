package io.github.quintond.wristline

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.UUID
import org.json.JSONObject

private const val KEYSTORE = "AndroidKeyStore"
private const val ALIAS = "environment-proof"
private const val COORDINATE_BYTES = 32

/** The P-256 key that sign-ins are bound to: a copied access token is useless without it. */
internal class ProofKey(private val pair: KeyPair) {
  private val publicKey = (pair.public as ECPublicKey).w.let { point ->
    JSONObject()
      .put("kty", "EC")
      .put("crv", "P-256")
      .put("x", base64Url(fixedWidth(point.affineX)))
      .put("y", base64Url(fixedWidth(point.affineY)))
  }

  /** A DPoP proof (RFC 9449) for one request. The server accepts each proof once. */
  fun proof(method: String, url: String, accessToken: String?): String {
    val header = JSONObject().put("typ", "dpop+jwt").put("alg", "ES256").put("jwk", publicKey)
    val claims = JSONObject()
      .put("jti", UUID.randomUUID().toString())
      .put("htm", method)
      .put("htu", url)
      .put("iat", System.currentTimeMillis() / 1000)
    if (accessToken != null) {
      val hash = MessageDigest.getInstance("SHA-256").digest(accessToken.toByteArray())
      claims.put("ath", base64Url(hash))
    }
    val content = listOf(header, claims).joinToString(".") { base64Url("$it".toByteArray()) }
    val signature = Signature.getInstance("SHA256withECDSA").run {
      initSign(pair.private)
      update(content.toByteArray())
      sign()
    }
    return "$content.${base64Url(joseSignature(signature))}"
  }

  companion object {
    /** Made on first use. The private half never leaves the Keystore. */
    @Synchronized
    fun ofThisWatch(): ProofKey {
      val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
      val entry = store.getEntry(ALIAS, null) as? KeyStore.PrivateKeyEntry
      if (entry != null) return ProofKey(KeyPair(entry.certificate.publicKey, entry.privateKey))
      val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
        .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
        .setDigests(KeyProperties.DIGEST_SHA256)
        .build()
      val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, KEYSTORE)
      return ProofKey(generator.apply { initialize(spec) }.generateKeyPair())
    }
  }
}

private fun base64Url(bytes: ByteArray) =
  Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

/** Java signs as DER, `30 len 02 len r 02 len s`; JOSE wants r and s side by side. */
private fun joseSignature(der: ByteArray): ByteArray {
  val rEnd = 4 + der[3]
  val r = BigInteger(der.copyOfRange(4, rEnd))
  val s = BigInteger(der.copyOfRange(rEnd + 2, der.size))
  return fixedWidth(r) + fixedWidth(s)
}

private fun fixedWidth(value: BigInteger): ByteArray {
  val bytes = value.toByteArray().takeLast(COORDINATE_BYTES).toByteArray()
  return ByteArray(COORDINATE_BYTES - bytes.size) + bytes
}
