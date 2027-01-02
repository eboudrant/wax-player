/** Whether a file is signed, through Java. */
package base

import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.InvalidKeySpecException
import java.security.spec.X509EncodedKeySpec

/** `signature` was made of `data` with SHA-256, by who has the key to this public one (a text, PEM). In Python the server asks the command `openssl` for it. */
fun verifySignature(key: ByteArray, signature: ByteArray, data: ByteArray): Boolean {
    val text = Regex("-----BEGIN PUBLIC KEY-----([^-]+)-----END PUBLIC KEY-----").find(key.decodeToString())?.groupValues?.get(1) ?: return false
    for ((kind, way) in listOf("RSA" to "SHA256withRSA", "EC" to "SHA256withECDSA")) {
        try {
            val k = KeyFactory.getInstance(kind).generatePublic(X509EncodedKeySpec(java.util.Base64.getMimeDecoder().decode(text)))
            return Signature.getInstance(way).run { initVerify(k); update(data); verify(signature) }
        } catch (e: InvalidKeySpecException) {
            // another kind
        } catch (e: GeneralSecurityException) {
            return false
        } catch (e: IllegalArgumentException) {
            return false
        }
    }
    return false
}
