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
                        enabled = true,
                        authMode = uniffi.scytale_ffi.FfiRelayAuthMode.IROH_SERVICES_API_KEY,
                        authSecret = "services1234567890abcdef",
                        quicPort = 7842u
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
                    enabled = true,
                    customHeaders = listOf(
                        uniffi.scytale_ffi.FfiHttpHeaderEntry("Authorization", "Bearer abc")
                    )
                )
            ),
            forceRelayOnly = true,
            socks5Proxy = "socks5h://127.0.0.1:9050"
        )
        assertEquals(1, (custom.irohRelayPolicy as FfiIrohRelayPolicy.CustomOnly).relays.size)
        assertEquals(1, custom.signalingEndpoints.size)
        assertTrue(custom.forceRelayOnly)
    }

    @Test
    fun relayConfigHelpersAutoDetectAuthParseHeadersAndPorts() {
        assertEquals(
            uniffi.scytale_ffi.FfiRelayAuthMode.IROH_SERVICES_API_KEY,
            org.scytale.app.ui.network.RelayConfigHelpers.detectAuthModeFromSecret("servicesabc123")
        )
        assertEquals(
            uniffi.scytale_ffi.FfiRelayAuthMode.IROH_SERVICES_API_KEY,
            org.scytale.app.ui.network.RelayConfigHelpers.detectAuthModeFromSecret("-----BEGIN OPENSSH PRIVATE KEY-----\n...")
        )
        assertEquals(
            uniffi.scytale_ffi.FfiRelayAuthMode.BEARER_TOKEN,
            org.scytale.app.ui.network.RelayConfigHelpers.detectAuthModeFromSecret("my-static-token")
        )
        assertEquals(
            uniffi.scytale_ffi.FfiRelayAuthMode.NONE,
            org.scytale.app.ui.network.RelayConfigHelpers.detectAuthModeFromSecret("   ")
        )

        val headers = org.scytale.app.ui.network.RelayConfigHelpers.parseCustomHeadersText(
            "Authorization: Bearer xyz123\n\nX-API-Key: key-42\n"
        )
        assertEquals(2, headers.size)
        assertEquals("Authorization", headers[0].name)
        assertEquals("Bearer xyz123", headers[0].value)
        assertEquals("X-API-Key", headers[1].name)
        assertEquals("key-42", headers[1].value)

        assertNull(org.scytale.app.ui.network.RelayConfigHelpers.parseQuicPortInput(""))
        assertEquals(0.toUShort(), org.scytale.app.ui.network.RelayConfigHelpers.parseQuicPortInput("0"))
        assertEquals(7842.toUShort(), org.scytale.app.ui.network.RelayConfigHelpers.parseQuicPortInput("7842"))
        assertEquals(
            "services…cdef",
            org.scytale.app.ui.network.RelayConfigHelpers.maskSecretForDisplay("services1234567890abcdef")
        )
    }

    @Test
    fun yuvRotationMapperProducesExactUprightPixelsForAllFourOrientations() {
        // 3x2 raw landscape sensor matrix:
        // [1, 2, 3]
        // [4, 5, 6]
        val src = byteArrayOf(1, 2, 3, 4, 5, 6)

        fun runRotation(deg: Int, dstW: Int, dstH: Int): List<Int> {
            val out = IntArray(dstW * dstH)
            org.scytale.app.media.YuvRotationMapper.rotateAndScalePlane(
                src = src,
                srcW = 3,
                srcH = 2,
                srcRowStride = 3,
                srcPixelStride = 1,
                rotationDegrees = deg,
                dstW = dstW,
                dstH = dstH,
            ) { dx, dy, v -> out[dy * dstW + dx] = v.toInt() }
            return out.toList()
        }

        // 0° unchanged (3x2)
        assertEquals(listOf(1, 2, 3, 4, 5, 6), runRotation(0, 3, 2))
        // 90° CW -> 2x3: [4,1 / 5,2 / 6,3]
        assertEquals(listOf(4, 1, 5, 2, 6, 3), runRotation(90, 2, 3))
        // 180° -> 3x2: [6,5,4 / 3,2,1]
        assertEquals(listOf(6, 5, 4, 3, 2, 1), runRotation(180, 3, 2))
        // 270° CW (90° CCW, typical Android front camera in portrait) -> 2x3: [3,6 / 2,5 / 1,4]
        assertEquals(listOf(3, 6, 2, 5, 1, 4), runRotation(270, 2, 3))

        // Strided semi-planar chroma plane (pixelStride = 2, rowStride = 6 for 3x2 logical samples)
        val stridedSrc = byteArrayOf(
            10, 99, 20, 99, 30, 99,
            40, 99, 50, 99, 60, 99,
        )
        val stridedOut = ByteArray(6)
        org.scytale.app.media.YuvRotationMapper.rotateAndScalePlaneToArray(
            src = stridedSrc,
            srcW = 3,
            srcH = 2,
            srcRowStride = 6,
            srcPixelStride = 2,
            rotationDegrees = 90,
            dst = stridedOut,
            dstW = 2,
            dstH = 3,
        )
        assertEquals(listOf(40, 10, 50, 20, 60, 30), stridedOut.map { it.toInt() })
    }

    @Test
    fun h264AnnexBScannerDistinguishesSpsPpsIdrFromDeltaFrames() {
        val spsPpsIdr = byteArrayOf(
            0x00, 0x00, 0x00, 0x01, 0x67, 0x42, 0x00, 0x1E, // SPS (type 7)
            0x00, 0x00, 0x00, 0x01, 0x68, 0xCE.toByte(),    // PPS (type 8)
            0x00, 0x00, 0x01, 0x65, 0x88.toByte(), 0x84.toByte() // 3-byte IDR (type 5)
        )
        assertTrue(org.scytale.app.media.H264AnnexB.containsSps(spsPpsIdr))
        assertTrue(org.scytale.app.media.H264AnnexB.containsIdr(spsPpsIdr))
        assertTrue(org.scytale.app.media.H264AnnexB.isKeyframeOrConfig(spsPpsIdr))

        val deltaPFrame = byteArrayOf(
            0x00, 0x00, 0x00, 0x01, 0x41, 0x9A.toByte(), 0x22, 0x33 // non-IDR slice (type 1)
        )
        assertEquals(false, org.scytale.app.media.H264AnnexB.containsSps(deltaPFrame))
        assertEquals(false, org.scytale.app.media.H264AnnexB.containsIdr(deltaPFrame))
        assertEquals(false, org.scytale.app.media.H264AnnexB.isKeyframeOrConfig(deltaPFrame))
    }

    @Test
    fun yuvColorGradingLutFiltersAndExposureWorkCorrectly() {
        val auto = org.scytale.app.media.VideoCallSettings.AUTO_DEFAULT
        assertTrue(auto.isAutoDefault)
        val idLut = org.scytale.app.media.YuvColorGradingLut.fromSettings(auto, applySoftwareExposure = true)
        assertTrue(idLut.isIdentity)

        // Monochrome flattens all U/V chroma samples to neutral 128
        val monoSettings = auto.copy(filter = org.scytale.app.media.VideoFilterPreset.MONO)
        assertEquals(false, monoSettings.isAutoDefault)
        val monoLut = org.scytale.app.media.YuvColorGradingLut.fromSettings(monoSettings, applySoftwareExposure = false)
        val y = byteArrayOf(100, 150.toByte())
        val u = byteArrayOf(60, 200.toByte())
        val v = byteArrayOf(50, 210.toByte())
        monoLut.applyInPlace(y, u, v)
        assertEquals(128, u[0].toInt() and 0xFF)
        assertEquals(128, u[1].toInt() and 0xFF)
        assertEquals(128, v[0].toInt() and 0xFF)
        assertEquals(128, v[1].toInt() and 0xFF)

        // Positive software exposure lifts Y luma while Warm tint raises V and lowers U
        val warmBright = auto.copy(exposureEv = 1.5f, tintShift = 0.8f)
        val warmLut = org.scytale.app.media.YuvColorGradingLut.fromSettings(warmBright, applySoftwareExposure = true)
        val y2 = byteArrayOf(100)
        val u2 = byteArrayOf(128.toByte())
        val v2 = byteArrayOf(128.toByte())
        warmLut.applyInPlace(y2, u2, v2)
        assertTrue((y2[0].toInt() and 0xFF) > 100)
        assertTrue((u2[0].toInt() and 0xFF) < 128)
        assertTrue((v2[0].toInt() and 0xFF) > 128)

        // Every resolution preset has 16-aligned dimensions for hardware H.264 encoders
        org.scytale.app.media.VideoResolutionPreset.entries.forEach { preset ->
            assertEquals(0, preset.shortEdge % 16)
            assertEquals(0, preset.longEdge % 16)
        }
    }

    @Test
    fun developerLogCodecQueriesAndRotatesFileUnderMaxSize() {
        val entries = listOf(
            org.scytale.app.logging.ScytaleLogEntry(
                id = 1,
                timestampMs = 1_700_000_001_000L,
                level = org.scytale.app.logging.ScytaleLogLevel.INFO,
                source = org.scytale.app.logging.LogSource.RUST,
                tag = "scytale_core::engine",
                message = "control conn id=4 closed: idle timeout"
            ),
            org.scytale.app.logging.ScytaleLogEntry(
                id = 2,
                timestampMs = 1_700_000_002_000L,
                level = org.scytale.app.logging.ScytaleLogLevel.ERROR,
                source = org.scytale.app.logging.LogSource.ANDROID,
                tag = "ScytaleVideo",
                message = "encoder reconfigure failed"
            ),
        )
        // Round-trip encode/decode
        val encoded = org.scytale.app.logging.ScytaleLogCodec.encodeLine(entries[0])
        val decoded = org.scytale.app.logging.ScytaleLogCodec.decodeLine(encoded, 1L)
        assertEquals(entries[0], decoded)

        // Query + source + level filtering
        val rustMatches = org.scytale.app.logging.ScytaleLogCodec.filterEntries(
            entries = entries,
            query = "timeout",
            levelFilter = org.scytale.app.logging.ScytaleLogLevel.INFO,
            sourceFilter = org.scytale.app.logging.LogSource.RUST,
        )
        assertEquals(1, rustMatches.size)
        assertEquals(1L, rustMatches[0].id)

        // Rolling file trimmer caps size cleanly on line boundaries
        val tmp = java.io.File.createTempFile("scytale-log-test-", ".log")
        try {
            val sb = StringBuilder()
            repeat(600) { idx ->
                sb.append(
                    org.scytale.app.logging.ScytaleLogCodec.encodeLine(
                        entries[0].copy(id = idx.toLong(), message = "entry-$idx-payload-padding-0123456789abcdef")
                    )
                ).append('\n')
            }
            tmp.writeText(sb.toString())
            assertTrue(tmp.length() > 36_000L)
            val after = org.scytale.app.logging.ScytaleLogCodec.trimFileToMaxBytes(tmp, 32L * 1024L)
            assertTrue(after <= 32L * 1024L)
            val lines = tmp.readLines()
            assertTrue(lines.isNotEmpty())
            assertTrue(org.scytale.app.logging.ScytaleLogCodec.decodeLine(lines.first(), 1L) != null)
            assertTrue(lines.last().contains("entry-599"))
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun themePaletteResolvesAllModesAccentsAndGlassTokens() {
        val defaultCfg = org.scytale.app.ui.theme.ScytaleThemeConfig()
        val darkTokens = org.scytale.app.ui.theme.ScytaleThemePalette.resolve(defaultCfg)
        assertEquals(false, darkTokens.isLight)
        assertEquals(org.scytale.app.ui.theme.AccentPreset.EMERALD.primaryArgb, darkTokens.primaryArgb)

        val oledTokens = org.scytale.app.ui.theme.ScytaleThemePalette.resolve(
            defaultCfg.copy(surfaceMode = org.scytale.app.ui.theme.SurfaceMode.OLED)
        )
        assertEquals(0xFF000000L, oledTokens.backgroundArgb)

        val lightTokens = org.scytale.app.ui.theme.ScytaleThemePalette.resolve(
            defaultCfg.copy(
                surfaceMode = org.scytale.app.ui.theme.SurfaceMode.LIGHT,
                accentPreset = org.scytale.app.ui.theme.AccentPreset.AMETHYST
            )
        )
        assertTrue(lightTokens.isLight)
        assertTrue(org.scytale.app.ui.theme.ScytaleThemePalette.relativeLuminance(lightTokens.backgroundArgb) > 0.85f)

        // Custom hue wraps cleanly and produces distinct colors at 0° (red) vs 120° (green) vs 240° (blue)
        val redCustom = org.scytale.app.ui.theme.ScytaleThemePalette.resolve(
            defaultCfg.copy(
                accentPreset = org.scytale.app.ui.theme.AccentPreset.CUSTOM,
                customHueDegrees = 360f
            )
        )
        val blueCustom = org.scytale.app.ui.theme.ScytaleThemePalette.resolve(
            defaultCfg.copy(
                accentPreset = org.scytale.app.ui.theme.AccentPreset.CUSTOM,
                customHueDegrees = 240f
            )
        )
        val redR = (redCustom.primaryArgb ushr 16) and 0xFFL
        val redB = redCustom.primaryArgb and 0xFFL
        val blueR = (blueCustom.primaryArgb ushr 16) and 0xFFL
        val blueB = blueCustom.primaryArgb and 0xFFL
        assertTrue(redR > redB)
        assertTrue(blueB > blueR)

        // Out-of-range glass/wallpaper config clamps safely
        val clamped = defaultCfg.copy(
            glassOpacity = 5.0f,
            wallpaperBlurDp = -10f,
            wallpaperDimAlpha = 2.0f,
            customHueDegrees = -30f
        ).clamped()
        assertEquals(0.85f, clamped.glassOpacity, 0.001f)
        assertEquals(0f, clamped.wallpaperBlurDp, 0.001f)
        assertEquals(0.75f, clamped.wallpaperDimAlpha, 0.001f)
        assertEquals(330f, clamped.customHueDegrees, 0.001f)
    }

    @Test
    fun oledPitchBlackEnergySaverKeepsSurfacesPureBlackWithHighContrastTextAndOutlines() {
        val pitchBlackCfg = org.scytale.app.ui.theme.ScytaleThemeConfig(
            surfaceMode = org.scytale.app.ui.theme.SurfaceMode.OLED,
            oledPitchBlack = true,
            accentPreset = org.scytale.app.ui.theme.AccentPreset.OCEAN,
        )
        assertTrue(pitchBlackCfg.isPitchBlackOled)
        val pbTokens = org.scytale.app.ui.theme.ScytaleThemePalette.resolve(pitchBlackCfg)
        assertTrue(pbTokens.isPitchBlackOled)
        assertEquals(0xFF000000L, pbTokens.backgroundArgb)
        assertEquals(0xFF000000L, pbTokens.surfaceArgb)
        assertEquals(0xFF000000L, pbTokens.glassFillArgb)
        assertEquals(0xFF000000L, pbTokens.glassElevatedFillArgb)
        assertEquals(0x00000000L, pbTokens.glassSheenTopArgb)
        // High-contrast readable primary text, cool-gray secondary text, and visible box outlines
        assertTrue(org.scytale.app.ui.theme.ScytaleThemePalette.relativeLuminance(pbTokens.onSurfaceArgb) > 0.90f)
        assertTrue(org.scytale.app.ui.theme.ScytaleThemePalette.relativeLuminance(pbTokens.onSurfaceVariantArgb) > 0.55f)
        assertTrue(org.scytale.app.ui.theme.ScytaleThemePalette.relativeLuminance(pbTokens.outlineArgb) > 0.25f)
        assertTrue(org.scytale.app.ui.theme.ScytaleThemePalette.relativeLuminance(pbTokens.glassBorderTopArgb) > 0.30f)

        // Turning Pitch-Black off while staying on OLED restores frosted glass fill & sheen
        val glassOledCfg = pitchBlackCfg.copy(oledPitchBlack = false)
        assertEquals(false, glassOledCfg.isPitchBlackOled)
        val glassOledTokens = org.scytale.app.ui.theme.ScytaleThemePalette.resolve(glassOledCfg)
        assertEquals(false, glassOledTokens.isPitchBlackOled)
        assertEquals(0xFF000000L, glassOledTokens.backgroundArgb)
        assertTrue(glassOledTokens.surfaceArgb != 0xFF000000L)
        assertTrue(glassOledTokens.glassFillArgb != 0xFF000000L)
        assertTrue(glassOledTokens.glassSheenTopArgb != 0x00000000L)

        // Dark and Light modes never activate pitch-black override even when oledPitchBlack = true
        val darkTokens = org.scytale.app.ui.theme.ScytaleThemePalette.resolve(
            pitchBlackCfg.copy(surfaceMode = org.scytale.app.ui.theme.SurfaceMode.DARK)
        )
        assertEquals(false, darkTokens.isPitchBlackOled)
    }

    @Test
    fun chatAttachmentHelpersFormatSizeDetectMimeAndSanitizeNames() {
        assertTrue(org.scytale.app.ui.chat.ChatAttachmentHelpers.isImageMime("image/jpeg"))
        assertTrue(org.scytale.app.ui.chat.ChatAttachmentHelpers.isImageMime("IMAGE/PNG"))
        assertEquals(false, org.scytale.app.ui.chat.ChatAttachmentHelpers.isImageMime("application/pdf"))
        assertEquals(false, org.scytale.app.ui.chat.ChatAttachmentHelpers.isImageMime(null))

        assertEquals("512 B", org.scytale.app.ui.chat.ChatAttachmentHelpers.formatFileSize(512L))
        assertEquals("1.5 KB", org.scytale.app.ui.chat.ChatAttachmentHelpers.formatFileSize(1536L))
        assertEquals("2.0 MB", org.scytale.app.ui.chat.ChatAttachmentHelpers.formatFileSize(2L * 1024L * 1024L))

        assertEquals(
            "quarterly_report.pdf",
            org.scytale.app.ui.chat.ChatAttachmentHelpers.sanitizeFileName("../quarterly:report.pdf")
        )
        assertEquals(
            "attachment.bin",
            org.scytale.app.ui.chat.ChatAttachmentHelpers.sanitizeFileName("   ")
        )
    }

    @Test
    fun chatNotificationFormatHandlesTextAttachmentsIdsAndForegroundSuppression() {
        assertEquals(
            "Hello from cellular!",
            org.scytale.app.telecom.ChatNotificationFormat.formatPreviewText("  Hello from cellular! ", null, null)
        )
        assertEquals(
            "\uD83D\uDCF7 Sent a photo",
            org.scytale.app.telecom.ChatNotificationFormat.formatPreviewText("", "sunset.jpg", "image/jpeg")
        )
        assertEquals(
            "\uD83D\uDCF7 Look at this",
            org.scytale.app.telecom.ChatNotificationFormat.formatPreviewText("Look at this", "sunset.jpg", "image/jpeg")
        )
        assertEquals(
            "\uD83D\uDCCE Sent specs.pdf",
            org.scytale.app.telecom.ChatNotificationFormat.formatPreviewText("", "specs.pdf", "application/pdf")
        )
        assertEquals(
            "\uD83D\uDCCE specs.pdf · Please review",
            org.scytale.app.telecom.ChatNotificationFormat.formatPreviewText("Please review", "specs.pdf", "application/pdf")
        )

        // Notification IDs are deterministic and never collide with call (4101) / reachability (4102) / summary (4999)
        val idA = org.scytale.app.telecom.ChatNotificationFormat.notificationIdForPeer("peer-alpha")
        val idB = org.scytale.app.telecom.ChatNotificationFormat.notificationIdForPeer("peer-beta")
        assertEquals(idA, org.scytale.app.telecom.ChatNotificationFormat.notificationIdForPeer("peer-alpha"))
        assertTrue(idA >= 5_000 && idA < 60_000)
        assertTrue(idB >= 5_000 && idB < 60_000)

        // Notify in background (even if chat screen was last open!), notify on another screen or another peer,
        // suppress only when app is actively in foreground on that exact chat thread
        assertTrue(org.scytale.app.telecom.ChatNotificationFormat.shouldNotify(false, "peer-a", "peer-a"))
        assertTrue(org.scytale.app.telecom.ChatNotificationFormat.shouldNotify(true, null, "peer-a"))
        assertTrue(org.scytale.app.telecom.ChatNotificationFormat.shouldNotify(true, "peer-b", "peer-a"))
        assertEquals(false, org.scytale.app.telecom.ChatNotificationFormat.shouldNotify(true, "peer-a", "peer-a"))
    }
}
