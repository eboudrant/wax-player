/** The encodings of East Asia, through Java. */
package base

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

private fun wide(name: String): Charset =
    if (!Regex("shift-jis|sjis|windows-31j|cp932|euc-(jp|kr)|gb2312|gbk|gb18030|big5").matches(name)) throw LookupError("unknown encoding: $name")
    else Charset.forName(mapOf("shift-jis" to "Shift_JIS", "sjis" to "Shift_JIS", "cp932" to "windows-31j")[name] ?: name)

private fun action(errors: String): CodingErrorAction =
    when (errors) {
        "strict" -> CodingErrorAction.REPORT
        "ignore" -> CodingErrorAction.IGNORE
        "replace" -> CodingErrorAction.REPLACE
        else -> throw LookupError("unknown error handler name '$errors'")
    }

internal fun decodeWide(x: ByteArray, name: String, errors: String): String {
    val from = wide(name).newDecoder().onMalformedInput(action(errors)).onUnmappableCharacter(action(errors))
    try {
        return from.decode(ByteBuffer.wrap(x)).toString()
    } catch (e: CharacterCodingException) {
        throw UnicodeError("'$name' codec can't decode: illegal multibyte sequence")
    }
}

internal fun encodeWide(x: String, name: String, errors: String): ByteArray {
    val to = wide(name).newEncoder().onMalformedInput(action(errors)).onUnmappableCharacter(action(errors))
    try {
        return to.encode(CharBuffer.wrap(x)).let { b -> ByteArray(b.remaining()).also { b.get(it) } }
    } catch (e: CharacterCodingException) {
        throw UnicodeError("'$name' codec can't encode: illegal multibyte sequence")
    }
}
