package com.pocketmod.app.editor

import android.util.Base64
import androidx.compose.runtime.Immutable
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

enum class CodecFormat(val label: String) {
    BASE64("Base64"),
    BASE64_GZIP("Base64 + Gzip"),
    URL_ENCODED("URL"),
    HEX("Hex")
}

@Immutable
data class DecodedStringResult(
    val format: CodecFormat,
    val decodedText: String,
    val isJsonObject: Boolean,
    val isUrlSafeBase64: Boolean = false,
    val hasBase64Padding: Boolean = true,
    val isUpperHex: Boolean = false
)

object StringCodec {

    private val urlPctRegex = Regex("%[0-9A-Fa-f]{2}")
    private val hexRegex = Regex("^[0-9A-Fa-f]{8,}$")
    private val allDigitsRegex = Regex("^[0-9]+$")
    private val base64CharsRegex = Regex("^[A-Za-z0-9+/=_-]+$")

    /**
     * Auto-detects URL-encoded, Base64 + Gzip, Base64 UTF-8, or Hex UTF-8 strings.
     * Returns null for ordinary plain text, plain JSON, numbers, or encrypted binary blobs.
     */
    fun detectAndDecode(raw: String): DecodedStringResult? {
        val trimmed = raw.trim()
        if (trimmed.length < 4 || trimmed.length > 300_000) return null

        // Plain JSON is not wrapped in another encoding
        if ((trimmed.startsWith("{") && trimmed.endsWith("}")) ||
            (trimmed.startsWith("[") && trimmed.endsWith("]"))
        ) {
            return null
        }

        // 1. URL-encoded strings (e.g. Unity PlayerPrefs %7B%22coins%22%3A100%7D or %20 text)
        if (trimmed.contains('%') && urlPctRegex.containsMatchIn(trimmed)) {
            val decoded = runCatching { URLDecoder.decode(trimmed, "UTF-8") }.getOrNull()
            if (decoded != null && decoded != trimmed && isReadableUtf8Text(decoded)) {
                val trimDec = decoded.trim()
                val isJson = trimDec.startsWith("{") && trimDec.endsWith("}") &&
                    runCatching { JSONObject(trimDec) }.isSuccess
                return DecodedStringResult(
                    format = CodecFormat.URL_ENCODED,
                    decodedText = decoded,
                    isJsonObject = isJson
                )
            }
        }

        // 2. Hex-encoded UTF-8 text or JSON (check before Base64 since hex chars are a subset of Base64)
        if (trimmed.length % 2 == 0 &&
            hexRegex.matches(trimmed) &&
            !allDigitsRegex.matches(trimmed)
        ) {
            val hexBytes = decodeHexBytes(trimmed)
            if (hexBytes != null && hexBytes.isNotEmpty()) {
                val decoded = runCatching { String(hexBytes, Charsets.UTF_8) }.getOrNull()
                if (decoded != null && isStrictReadableHexText(decoded)) {
                    val trimDec = decoded.trim()
                    val isJson = trimDec.startsWith("{") && trimDec.endsWith("}") &&
                        runCatching { JSONObject(trimDec) }.isSuccess
                    val isUpper = trimmed.any { it in 'A'..'F' } && trimmed.none { it in 'a'..'f' }
                    return DecodedStringResult(
                        format = CodecFormat.HEX,
                        decodedText = decoded,
                        isJsonObject = isJson,
                        isUpperHex = isUpper
                    )
                }
            }
        }

        // 3. Base64 & Base64 + Gzip
        val compact = trimmed.filterNot { it == '\n' || it == '\r' || it == ' ' || it == '\t' }
        if (compact.length >= 8 && base64CharsRegex.matches(compact)) {
            // Avoid mistaking plain English words/identifiers for unpadded Base64 unless length >= 12 or has '=' or '+/'
            val hasB64Signal = compact.endsWith("=") || compact.contains('+') || compact.contains('/') ||
                compact.startsWith("H4sI") || compact.startsWith("eyJ") || compact.length >= 12
            if (hasB64Signal && compact.length % 4 != 1) {
                val isUrlSafe = compact.contains('-') || compact.contains('_')
                val hasPadding = compact.endsWith("=")
                val flags = if (isUrlSafe) Base64.URL_SAFE else Base64.DEFAULT
                val rawBytes = runCatching { Base64.decode(compact, flags) }.getOrNull()
                if (rawBytes != null && rawBytes.size >= 2) {
                    // Check Gzip magic header 0x1F 0x8B
                    val isGzip = (rawBytes[0].toInt() and 0xFF) == 0x1F &&
                        (rawBytes[1].toInt() and 0xFF) == 0x8B
                    if (isGzip) {
                        val gunzipped = gunzipBytes(rawBytes)
                        if (gunzipped != null) {
                            val decoded = runCatching { String(gunzipped, Charsets.UTF_8) }.getOrNull()
                            if (decoded != null && isReadableUtf8Text(decoded)) {
                                val trimDec = decoded.trim()
                                val isJson = trimDec.startsWith("{") && trimDec.endsWith("}") &&
                                    runCatching { JSONObject(trimDec) }.isSuccess
                                return DecodedStringResult(
                                    format = CodecFormat.BASE64_GZIP,
                                    decodedText = decoded,
                                    isJsonObject = isJson,
                                    isUrlSafeBase64 = isUrlSafe,
                                    hasBase64Padding = hasPadding
                                )
                            }
                        }
                    } else {
                        val decoded = runCatching { String(rawBytes, Charsets.UTF_8) }.getOrNull()
                        if (decoded != null && isStrictReadableBase64Text(decoded, compact)) {
                            val trimDec = decoded.trim()
                            val isJson = trimDec.startsWith("{") && trimDec.endsWith("}") &&
                                runCatching { JSONObject(trimDec) }.isSuccess
                            return DecodedStringResult(
                                format = CodecFormat.BASE64,
                                decodedText = decoded,
                                isJsonObject = isJson,
                                isUrlSafeBase64 = isUrlSafe,
                                hasBase64Padding = hasPadding
                            )
                        }
                    }
                }
            }
        }

        return null
    }

    /**
     * Explicit decode for a user-chosen codec in the Edit Dialog.
     */
    fun decodeAs(raw: String, format: CodecFormat): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        return when (format) {
            CodecFormat.URL_ENCODED -> runCatching { URLDecoder.decode(trimmed, "UTF-8") }.getOrNull()
            CodecFormat.HEX -> {
                val clean = trimmed.filterNot { it.isWhitespace() }
                if (clean.length % 2 != 0 || !Regex("^[0-9A-Fa-f]+$").matches(clean)) return null
                val bytes = decodeHexBytes(clean) ?: return null
                runCatching { String(bytes, Charsets.UTF_8) }.getOrNull()
            }
            CodecFormat.BASE64 -> {
                val compact = trimmed.filterNot { it.isWhitespace() }
                val flags = if (compact.contains('-') || compact.contains('_')) Base64.URL_SAFE else Base64.DEFAULT
                val bytes = runCatching { Base64.decode(compact, flags) }.getOrNull() ?: return null
                runCatching { String(bytes, Charsets.UTF_8) }.getOrNull()
            }
            CodecFormat.BASE64_GZIP -> {
                val compact = trimmed.filterNot { it.isWhitespace() }
                val flags = if (compact.contains('-') || compact.contains('_')) Base64.URL_SAFE else Base64.DEFAULT
                val bytes = runCatching { Base64.decode(compact, flags) }.getOrNull() ?: return null
                val unzipped = gunzipBytes(bytes) ?: return null
                runCatching { String(unzipped, Charsets.UTF_8) }.getOrNull()
            }
        }
    }

    /**
     * Encodes plain text into the target format.
     */
    fun encode(
        plainText: String,
        format: CodecFormat,
        urlSafeBase64: Boolean = false,
        base64Padding: Boolean = true,
        upperHex: Boolean = false
    ): String {
        return when (format) {
            CodecFormat.URL_ENCODED -> {
                URLEncoder.encode(plainText, "UTF-8").replace("+", "%20")
            }
            CodecFormat.HEX -> {
                val bytes = plainText.toByteArray(Charsets.UTF_8)
                val chars = if (upperHex) "0123456789ABCDEF" else "0123456789abcdef"
                val out = CharArray(bytes.size * 2)
                for (i in bytes.indices) {
                    val v = bytes[i].toInt() and 0xFF
                    out[i * 2] = chars[v ushr 4]
                    out[i * 2 + 1] = chars[v and 0x0F]
                }
                String(out)
            }
            CodecFormat.BASE64 -> {
                var flags = Base64.NO_WRAP
                if (urlSafeBase64) flags = flags or Base64.URL_SAFE
                if (!base64Padding) flags = flags or Base64.NO_PADDING
                Base64.encodeToString(plainText.toByteArray(Charsets.UTF_8), flags)
            }
            CodecFormat.BASE64_GZIP -> {
                val gzBytes = gzipBytes(plainText.toByteArray(Charsets.UTF_8))
                var flags = Base64.NO_WRAP
                if (urlSafeBase64) flags = flags or Base64.URL_SAFE
                if (!base64Padding) flags = flags or Base64.NO_PADDING
                Base64.encodeToString(gzBytes, flags)
            }
        }
    }

    fun reencodeMatching(
        newPlainText: String,
        detected: DecodedStringResult
    ): String {
        return encode(
            plainText = newPlainText,
            format = detected.format,
            urlSafeBase64 = detected.isUrlSafeBase64,
            base64Padding = detected.hasBase64Padding,
            upperHex = detected.isUpperHex
        )
    }

    /**
     * Extracts a JSONObject from either plain JSON OR URL/Base64/Base64+Gzip/Hex-encoded JSON.
     * Returns Pair(JSONObject, DecodedStringResult?) where second is null if plain JSON.
     */
    fun extractJsonObject(raw: String): Pair<JSONObject, DecodedStringResult?>? {
        val trimmed = raw.trim()
        if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
            val obj = runCatching { JSONObject(trimmed) }.getOrNull() ?: return null
            return obj to null
        }
        val decoded = detectAndDecode(trimmed) ?: return null
        if (!decoded.isJsonObject) return null
        val obj = runCatching { JSONObject(decoded.decodedText.trim()) }.getOrNull() ?: return null
        return obj to decoded
    }

    /**
     * Re-encodes updated JSON string into the exact same wrapper encoding as originalRaw.
     */
    fun reencodeJsonMatching(originalRaw: String, updatedJson: String): String {
        val trimmed = originalRaw.trim()
        if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
            return updatedJson
        }
        val detected = detectAndDecode(trimmed)
        return if (detected != null) {
            reencodeMatching(updatedJson, detected)
        } else {
            updatedJson
        }
    }

    fun isEncodedBlob(raw: String): Boolean {
        val trimmed = raw.trim()
        if ((trimmed.startsWith("{") && trimmed.endsWith("}")) ||
            (trimmed.startsWith("[") && trimmed.endsWith("]"))
        ) return true
        return detectAndDecode(trimmed) != null
    }

    private fun decodeHexBytes(hex: String): ByteArray? {
        if (hex.length % 2 != 0) return null
        val out = ByteArray(hex.length / 2)
        for (i in out.indices) {
            val hi = Character.digit(hex[i * 2], 16)
            val lo = Character.digit(hex[i * 2 + 1], 16)
            if (hi < 0 || lo < 0) return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    private fun gunzipBytes(compressed: ByteArray): ByteArray? {
        return runCatching {
            GZIPInputStream(ByteArrayInputStream(compressed)).use { gis ->
                val baos = ByteArrayOutputStream(compressed.size * 2)
                val buf = ByteArray(8192)
                var total = 0
                while (true) {
                    val n = gis.read(buf)
                    if (n <= 0) break
                    total += n
                    if (total > 512_000) return null // Guard against zip bombs
                    baos.write(buf, 0, n)
                }
                baos.toByteArray()
            }
        }.getOrNull()
    }

    private fun gzipBytes(plain: ByteArray): ByteArray {
        val baos = ByteArrayOutputStream(plain.size)
        GZIPOutputStream(baos).use { gos ->
            gos.write(plain)
        }
        return baos.toByteArray()
    }

    private fun isReadableUtf8Text(text: String): Boolean {
        if (text.isEmpty()) return false
        var bad = 0
        for (ch in text) {
            if (ch == '\uFFFD') return false
            val code = ch.code
            val ok = code in 32..126 || ch == '\n' || ch == '\r' || ch == '\t' || (code >= 160 && !Character.isISOControl(ch))
            if (!ok) bad++
        }
        return bad == 0 || bad.toFloat() / text.length < 0.02f
    }

    private fun isStrictReadableBase64Text(decoded: String, originalCompact: String): Boolean {
        if (decoded.length < 2) return false
        if (!isReadableUtf8Text(decoded)) return false
        val trimDec = decoded.trim()
        // JSON or XML or key=value pairs are always genuine decoded strings
        if ((trimDec.startsWith("{") && trimDec.endsWith("}")) ||
            (trimDec.startsWith("[") && trimDec.endsWith("]")) ||
            (trimDec.startsWith("<") && trimDec.endsWith(">"))
        ) {
            return true
        }
        // Require ASCII printable characters and meaningful structure (avoid decoding ordinary words like "tutorial_done")
        val allAsciiPrintable = decoded.all { it.code in 32..126 || it == '\n' || it == '\r' || it == '\t' }
        if (!allAsciiPrintable) return false
        val looksLikePlainWord = Regex("^[A-Za-z][A-Za-z0-9_.-]*$").matches(originalCompact) &&
            !originalCompact.endsWith("=")
        if (looksLikePlainWord) {
            // Only accept unpadded alphanumeric Base64 if decoded text looks clearly structured (digits/JSON/punctuation)
            val hasStructure = trimDec.any { it in setOf(':', '=', ',', ' ', '{', '[', '/', ';', '|') } ||
                trimDec.all { it.isDigit() }
            if (!hasStructure) return false
        }
        return true
    }

    private fun isStrictReadableHexText(decoded: String): Boolean {
        if (decoded.length < 4) return false
        if (!decoded.all { it.code in 32..126 || it == '\n' || it == '\r' || it == '\t' }) return false
        val trimDec = decoded.trim()
        if ((trimDec.startsWith("{") && trimDec.endsWith("}")) ||
            (trimDec.startsWith("[") && trimDec.endsWith("]"))
        ) return true
        // Require majority alphanumeric/punctuation structure so random hex hashes don't false-trigger
        val lettersAndDigits = decoded.count { it.isLetterOrDigit() || it == ' ' || it == ':' || it == '=' || it == ',' }
        return lettersAndDigits.toFloat() / decoded.length >= 0.85f
    }
}
