package dev.vwtotp.core

import java.net.URLDecoder
import java.nio.ByteBuffer
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.math.pow

enum class TotpAlgorithm(val hmacName: String) {
    SHA1("HmacSHA1"),
    SHA256("HmacSHA256"),
    SHA512("HmacSHA512"),
    STEAM("HmacSHA1"),
}

data class TotpSpec(
    val secretBytes: ByteArray,
    val algorithm: TotpAlgorithm = TotpAlgorithm.SHA1,
    val digits: Int = 6,
    val periodSeconds: Int = 30,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is TotpSpec) return false
        return secretBytes.contentEquals(other.secretBytes) &&
            algorithm == other.algorithm &&
            digits == other.digits &&
            periodSeconds == other.periodSeconds
    }

    override fun hashCode(): Int {
        var r = secretBytes.contentHashCode()
        r = 31 * r + algorithm.hashCode()
        r = 31 * r + digits
        r = 31 * r + periodSeconds
        return r
    }
}

data class TotpCode(
    val code: String,
    val remainingSeconds: Int,
    val periodSeconds: Int,
) {
    fun formatted(): String = when (code.length) {
        6 -> "${code.substring(0, 3)} ${code.substring(3)}"
        8 -> "${code.substring(0, 4)} ${code.substring(4)}"
        else -> code
    }
}

object TotpGenerator {
    private const val STEAM_ALPHABET = "23456789BCDFGHJKMNPQRTVWXY"

    fun parse(rawTotp: String): TotpSpec {
        val trimmed = rawTotp.trim()
        require(trimmed.isNotEmpty()) { "Empty TOTP secret" }

        if (trimmed.startsWith("steam://", ignoreCase = true)) {
            val secret = trimmed.substringAfter("://").substringBefore('?').trim()
            return TotpSpec(
                secretBytes = decodeBase32(secret),
                algorithm = TotpAlgorithm.STEAM,
                digits = 5,
                periodSeconds = 30,
            )
        }

        if (trimmed.startsWith("otpauth://", ignoreCase = true)) {
            // Parse query leniently without java.net.URI so unescaped spaces, brackets, or
            // Unicode in labels/issuers (e.g. "Nintendo Account:user") never fail parsing.
            val queryIdx = trimmed.indexOf('?')
            val rawQuery = if (queryIdx >= 0) trimmed.substring(queryIdx + 1).substringBefore('#') else ""
            val params = parseQuery(rawQuery)
            val secret = params["secret"]?.takeIf { it.isNotBlank() }
                ?: throw IllegalArgumentException("otpauth URI missing secret parameter")
            val isSteam = params["encoder"]?.trim()?.equals("steam", ignoreCase = true) == true
            val normalizedAlg = params["algorithm"]?.trim()?.uppercase()?.replace("-", "")
            val algorithm = when {
                isSteam -> TotpAlgorithm.STEAM
                normalizedAlg == "SHA256" -> TotpAlgorithm.SHA256
                normalizedAlg == "SHA512" -> TotpAlgorithm.SHA512
                else -> TotpAlgorithm.SHA1
            }
            val digits = if (isSteam) 5 else (params["digits"]?.trim()?.toIntOrNull()?.coerceIn(4, 10) ?: 6)
            val period = params["period"]?.trim()?.toIntOrNull()?.coerceAtLeast(1) ?: 30
            return TotpSpec(
                secretBytes = decodeBase32(secret),
                algorithm = algorithm,
                digits = digits,
                periodSeconds = period,
            )
        }

        return TotpSpec(secretBytes = decodeBase32(trimmed))
    }

    fun generate(spec: TotpSpec, epochSeconds: Long = System.currentTimeMillis() / 1000L): TotpCode {
        val period = spec.periodSeconds.toLong()
        val counter = Math.floorDiv(epochSeconds, period)
        val elapsed = Math.floorMod(epochSeconds, period).toInt()
        val remaining = (period - elapsed).toInt()

        val counterBytes = ByteBuffer.allocate(8).putLong(counter).array()
        val mac = Mac.getInstance(spec.algorithm.hmacName)
        mac.init(SecretKeySpec(spec.secretBytes, spec.algorithm.hmacName))
        val hash = mac.doFinal(counterBytes)

        val offset = hash[hash.size - 1].toInt() and 0x0F
        var binary = ((hash[offset].toInt() and 0x7F) shl 24) or
            ((hash[offset + 1].toInt() and 0xFF) shl 16) or
            ((hash[offset + 2].toInt() and 0xFF) shl 8) or
            (hash[offset + 3].toInt() and 0xFF)

        val code = if (spec.algorithm == TotpAlgorithm.STEAM) {
            buildString(5) {
                repeat(5) {
                    append(STEAM_ALPHABET[binary % STEAM_ALPHABET.length])
                    binary /= STEAM_ALPHABET.length
                }
            }
        } else {
            val modulus = 10.0.pow(spec.digits).toInt()
            (binary % modulus).toString().padStart(spec.digits, '0')
        }

        return TotpCode(code = code, remainingSeconds = remaining, periodSeconds = spec.periodSeconds)
    }

    fun decodeBase32(input: String): ByteArray {
        val cleaned = buildString(input.length) {
            for (ch in input) {
                if (!ch.isWhitespace() && ch != '-' && ch != '=') {
                    append(ch.uppercaseChar())
                }
            }
        }
        require(cleaned.isNotEmpty()) { "Empty Base32 secret" }

        val out = ByteArray((cleaned.length * 5) / 8)
        var buffer = 0
        var bitsLeft = 0
        var outIndex = 0

        for (ch in cleaned) {
            val value = when (ch) {
                in 'A'..'Z' -> ch - 'A'
                in '2'..'7' -> ch - '2' + 26
                else -> throw IllegalArgumentException("Invalid Base32 character: $ch")
            }
            buffer = (buffer shl 5) or value
            bitsLeft += 5
            if (bitsLeft >= 8) {
                bitsLeft -= 8
                out[outIndex++] = ((buffer ushr bitsLeft) and 0xFF).toByte()
            }
        }
        require(outIndex > 0) { "Base32 secret too short" }
        return if (outIndex == out.size) out else out.copyOf(outIndex)
    }

    private fun parseQuery(rawQuery: String): Map<String, String> {
        if (rawQuery.isBlank()) return emptyMap()
        val result = mutableMapOf<String, String>()
        for (pair in rawQuery.split('&')) {
            val idx = pair.indexOf('=')
            if (idx > 0) {
                val rawKey = pair.substring(0, idx)
                val rawVal = pair.substring(idx + 1)
                val key = runCatching { URLDecoder.decode(rawKey, Charsets.UTF_8.name()) }
                    .getOrDefault(rawKey)
                    .trim()
                    .lowercase()
                val value = runCatching { URLDecoder.decode(rawVal, Charsets.UTF_8.name()) }
                    .getOrDefault(rawVal)
                result[key] = value
            }
        }
        return result
    }
}
