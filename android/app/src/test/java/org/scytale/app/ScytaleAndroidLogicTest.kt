package org.scytale.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.scytale.app.media.AudioCallPipeline
import uniffi.scytale_ffi.FfiDiscoveryConfig
import uniffi.scytale_ffi.FfiIrohRelayPolicy
import uniffi.scytale_ffi.FfiNetworkProfile
import uniffi.scytale_ffi.FfiRelayServer
import uniffi.scytale_ffi.FfiSignalingBackendKind
import uniffi.scytale_ffi.FfiSignalingEndpoint

class ScytaleAndroidLogicTest {

    @Test
    fun deepLinkParserDistinguishesContactPairingAndNetworkProfileUris() {
        val pair = ScytaleDeepLinkParser.parse("  scytale://pair?v=1&d=abc123  ")
        assertTrue(pair is ScytaleDeepLink.ContactPairing)
        assertEquals("scytale://pair?v=1&d=abc123", (pair as ScytaleDeepLink.ContactPairing).uri)

        val profile = ScytaleDeepLinkParser.parse("scytale-net://profile?v=1&d=xyz789")
        assertTrue(profile is ScytaleDeepLink.NetworkProfileImport)
        assertEquals(
            "scytale-net://profile?v=1&d=xyz789",
            (profile as ScytaleDeepLink.NetworkProfileImport).uri
        )

        assertNull(ScytaleDeepLinkParser.parse("https://example.org/other"))
        assertNull(ScytaleDeepLinkParser.parse(null))
        assertNull(ScytaleDeepLinkParser.parse("   "))
    }

    @Test
    fun safetyNumber60DigitsSplitIntoThreeRowsOfFourFiveDigitGroups() {
        val sample60 = "012345678901234567890123456789012345678901234567890123456789"
        val groups = sample60.chunked(5)
        assertEquals(12, groups.size)
        val rows = groups.chunked(4)
        assertEquals(3, rows.size)
        assertEquals(listOf("01234", "56789", "01234", "56789"), rows[0])
    }

    @Test
    fun audioPipelineConstantsMatch20msWidebandVoiceFrames() {
        assertEquals(16_000, AudioCallPipeline.SAMPLE_RATE_HZ)
        assertEquals(0x00.toByte(), AudioCallPipeline.CODEC_TAG_WB_PCM16)
    }

    @Test
    fun networkProfileModelSupportsZeroServerAndCustomRelayConfigurations() {
        val zeroServer = FfiNetworkProfile(
            id = "default-lan",
            name = "Zero-Server (LAN & Direct)",
            irohRelayPolicy = FfiIrohRelayPolicy.Disabled,
            discovery = FfiDiscoveryConfig(
                enableMdns = true,
                customPkarrUrl = null,
                enablePublicDnsLookup = false
            ),
            signalingEndpoints = emptyList(),
            forceRelayOnly = false,
            socks5Proxy = null
        )
        assertTrue(zeroServer.irohRelayPolicy is FfiIrohRelayPolicy.Disabled)
        assertTrue(zeroServer.signalingEndpoints.isEmpty())

        val custom = FfiNetworkProfile(
            id = "custom-1",
            name = "Self-Hosted Stack",
            irohRelayPolicy = FfiIrohRelayPolicy.CustomOnly(
                relays = listOf(
                    FfiRelayServer(
                        url = "https://relay.example.org",
                        name = "My Iroh Relay",
                        enabled = true
                    )
                )
            ),
            discovery = FfiDiscoveryConfig(
                enableMdns = true,
                customPkarrUrl = "https://pkarr.example.org",
                enablePublicDnsLookup = false
            ),
            signalingEndpoints = listOf(
                FfiSignalingEndpoint(
                    id = "sig-1",
                    kind = FfiSignalingBackendKind.NOSTR_RELAY,
                    url = "wss://nostr.example.org",
                    label = "My Nostr Relay",
                    enabled = true
                )
            ),
            forceRelayOnly = true,
            socks5Proxy = "socks5h://127.0.0.1:9050"
        )
        assertEquals(1, (custom.irohRelayPolicy as FfiIrohRelayPolicy.CustomOnly).relays.size)
        assertEquals(1, custom.signalingEndpoints.size)
        assertTrue(custom.forceRelayOnly)
    }
}
