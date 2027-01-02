/** Whether a file is signed, through OpenSSL. */
package base

import openssl.o_signed

/** `signature` was made of `data` with SHA-256, by who has the key to this public one (a text, PEM). In Python the server asks the command `openssl` for it. */
fun verifySignature(key: ByteArray, signature: ByteArray, data: ByteArray): Boolean =
    signature.isNotEmpty() && key.seen { k -> signature.seen { s -> data.seen { o_signed(k, key.size, s, signature.size, it, data.size.toLong()) } } } == 1
