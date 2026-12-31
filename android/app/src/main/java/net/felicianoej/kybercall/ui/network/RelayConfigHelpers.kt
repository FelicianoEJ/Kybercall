package net.felicianoej.kybercall.ui.network

import uniffi.kybercall_ffi.FfiHttpHeaderEntry
import uniffi.kybercall_ffi.FfiRelayAuthMode

/**
 * Pure-Kotlin parsing, auto-detection, and masking utilities for custom relay authentication
 * credentials, QUIC Address Discovery port overrides, and custom HTTP request headers.
 */
object RelayConfigHelpers {

    /**
     * Auto-detects the appropriate Iroh relay authentication mode from a pasted secret:
     * - `services...` (Iroh Services project API key ticket) or OpenSSH PEM -> [FfiRelayAuthMode.IROH_SERVICES_API_KEY]
     * - Any other non-blank credential -> [FfiRelayAuthMode.BEARER_TOKEN]
     * - Blank -> [FfiRelayAuthMode.NONE]
     */
    fun detectAuthModeFromSecret(rawSecret: String): FfiRelayAuthMode {
        val trimmed = rawSecret.trim()
        return when {
            trimmed.isEmpty() -> FfiRelayAuthMode.NONE
            trimmed.startsWith("services", ignoreCase = false) ||
                trimmed.startsWith("-----BEGIN ") -> FfiRelayAuthMode.IROH_SERVICES_API_KEY
            else -> FfiRelayAuthMode.BEARER_TOKEN
        }
    }

    /**
     * Parses multi-line `Header-Name: Value` text into [FfiHttpHeaderEntry] items.
     * Blank lines are ignored; malformed lines without `:` throw [IllegalArgumentException].
     */
    fun parseCustomHeadersText(raw: String): List<FfiHttpHeaderEntry> {
        val out = mutableListOf<FfiHttpHeaderEntry>()
        for (line in raw.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            val colonIdx = trimmed.indexOf(':')
            require(colonIdx > 0) {
                "Invalid header line '$trimmed' (expected 'Header-Name: value')"
            }
            val name = trimmed.substring(0, colonIdx).trim()
            val value = trimmed.substring(colonIdx + 1).trim()
            require(name.isNotEmpty() && !name.any { it.isWhitespace() }) {
                "Invalid header name '$name'"
            }
            out += FfiHttpHeaderEntry(name = name, value = value)
        }
        return out
    }

    fun formatCustomHeadersText(headers: List<FfiHttpHeaderEntry>): String =
        headers.joinToString("\n") { "${it.name}: ${it.value}" }

    /**
     * Parses an optional QUIC Address Discovery (QAD) UDP port override:
     * - Blank -> `null` (use Iroh default port 7842)
     * - `"0"` -> `0u` (disable QAD / HTTPS-only relay)
     * - `"1".."65535"` -> explicit UDP port
     */
    fun parseQuicPortInput(raw: String): UShort? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val parsed = trimmed.toIntOrNull()
            ?: throw IllegalArgumentException("QAD port must be a number between 0 and 65535")
        require(parsed in 0..65535) { "QAD port must be between 0 and 65535" }
        return parsed.toUShort()
    }

    fun maskSecretForDisplay(secret: String?): String {
        val trimmed = secret?.trim().orEmpty()
        if (trimmed.isEmpty()) return "None"
        if (trimmed.length <= 10) return "••••••"
        val prefix = if (trimmed.startsWith("services")) "services" else trimmed.take(4)
        return "$prefix…${trimmed.takeLast(4)}"
    }
}
