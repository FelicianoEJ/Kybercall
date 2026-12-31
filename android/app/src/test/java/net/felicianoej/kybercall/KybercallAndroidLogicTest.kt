package net.felicianoej.kybercall

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import net.felicianoej.kybercall.media.AudioCallPipeline
import uniffi.kybercall_ffi.FfiDiscoveryConfig
import uniffi.kybercall_ffi.FfiIrohRelayPolicy
import uniffi.kybercall_ffi.FfiNetworkProfile
import uniffi.kybercall_ffi.FfiRelayServer
import uniffi.kybercall_ffi.FfiSignalingBackendKind
import uniffi.kybercall_ffi.FfiSignalingEndpoint

class KybercallAndroidLogicTest {

    @Test
    fun deepLinkParserDistinguishesContactPairingAndNetworkProfileUris() {
        val pair = KybercallDeepLinkParser.parse("  kybercall://pair?v=1&d=abc123  ")
        assertTrue(pair is KybercallDeepLink.ContactPairing)
        assertEquals("kybercall://pair?v=1&d=abc123", (pair as KybercallDeepLink.ContactPairing).uri)

        val profile = KybercallDeepLinkParser.parse("kybercall-net://profile?v=1&d=xyz789")
        assertTrue(profile is KybercallDeepLink.NetworkProfileImport)
        assertEquals(
            "kybercall-net://profile?v=1&d=xyz789",
            (profile as KybercallDeepLink.NetworkProfileImport).uri
        )

        assertNull(KybercallDeepLinkParser.parse("https://example.org/other"))
        assertNull(KybercallDeepLinkParser.parse(null))
        assertNull(KybercallDeepLinkParser.parse("   "))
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
                        authMode = uniffi.kybercall_ffi.FfiRelayAuthMode.IROH_SERVICES_API_KEY,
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
                        uniffi.kybercall_ffi.FfiHttpHeaderEntry("Authorization", "Bearer abc")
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
            uniffi.kybercall_ffi.FfiRelayAuthMode.IROH_SERVICES_API_KEY,
            net.felicianoej.kybercall.ui.network.RelayConfigHelpers.detectAuthModeFromSecret("servicesabc123")
        )
        assertEquals(
            uniffi.kybercall_ffi.FfiRelayAuthMode.IROH_SERVICES_API_KEY,
            net.felicianoej.kybercall.ui.network.RelayConfigHelpers.detectAuthModeFromSecret("-----BEGIN OPENSSH PRIVATE KEY-----\n...")
        )
        assertEquals(
            uniffi.kybercall_ffi.FfiRelayAuthMode.BEARER_TOKEN,
            net.felicianoej.kybercall.ui.network.RelayConfigHelpers.detectAuthModeFromSecret("my-static-token")
        )
        assertEquals(
            uniffi.kybercall_ffi.FfiRelayAuthMode.NONE,
            net.felicianoej.kybercall.ui.network.RelayConfigHelpers.detectAuthModeFromSecret("   ")
        )

        val headers = net.felicianoej.kybercall.ui.network.RelayConfigHelpers.parseCustomHeadersText(
            "Authorization: Bearer xyz123\n\nX-API-Key: key-42\n"
        )
        assertEquals(2, headers.size)
        assertEquals("Authorization", headers[0].name)
        assertEquals("Bearer xyz123", headers[0].value)
        assertEquals("X-API-Key", headers[1].name)
        assertEquals("key-42", headers[1].value)

        assertNull(net.felicianoej.kybercall.ui.network.RelayConfigHelpers.parseQuicPortInput(""))
        assertEquals(0.toUShort(), net.felicianoej.kybercall.ui.network.RelayConfigHelpers.parseQuicPortInput("0"))
        assertEquals(7842.toUShort(), net.felicianoej.kybercall.ui.network.RelayConfigHelpers.parseQuicPortInput("7842"))
        assertEquals(
            "services…cdef",
            net.felicianoej.kybercall.ui.network.RelayConfigHelpers.maskSecretForDisplay("services1234567890abcdef")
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
            net.felicianoej.kybercall.media.YuvRotationMapper.rotateAndScalePlane(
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
        net.felicianoej.kybercall.media.YuvRotationMapper.rotateAndScalePlaneToArray(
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
        assertTrue(net.felicianoej.kybercall.media.H264AnnexB.containsSps(spsPpsIdr))
        assertTrue(net.felicianoej.kybercall.media.H264AnnexB.containsIdr(spsPpsIdr))
        assertTrue(net.felicianoej.kybercall.media.H264AnnexB.isKeyframeOrConfig(spsPpsIdr))

        val deltaPFrame = byteArrayOf(
            0x00, 0x00, 0x00, 0x01, 0x41, 0x9A.toByte(), 0x22, 0x33 // non-IDR slice (type 1)
        )
        assertEquals(false, net.felicianoej.kybercall.media.H264AnnexB.containsSps(deltaPFrame))
        assertEquals(false, net.felicianoej.kybercall.media.H264AnnexB.containsIdr(deltaPFrame))
        assertEquals(false, net.felicianoej.kybercall.media.H264AnnexB.isKeyframeOrConfig(deltaPFrame))
    }

    @Test
    fun yuvColorGradingLutFiltersAndExposureWorkCorrectly() {
        val auto = net.felicianoej.kybercall.media.VideoCallSettings.AUTO_DEFAULT
        assertTrue(auto.isAutoDefault)
        val idLut = net.felicianoej.kybercall.media.YuvColorGradingLut.fromSettings(auto, applySoftwareExposure = true)
        assertTrue(idLut.isIdentity)

        // Monochrome flattens all U/V chroma samples to neutral 128
        val monoSettings = auto.copy(filter = net.felicianoej.kybercall.media.VideoFilterPreset.MONO)
        assertEquals(false, monoSettings.isAutoDefault)
        val monoLut = net.felicianoej.kybercall.media.YuvColorGradingLut.fromSettings(monoSettings, applySoftwareExposure = false)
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
        val warmLut = net.felicianoej.kybercall.media.YuvColorGradingLut.fromSettings(warmBright, applySoftwareExposure = true)
        val y2 = byteArrayOf(100)
        val u2 = byteArrayOf(128.toByte())
        val v2 = byteArrayOf(128.toByte())
        warmLut.applyInPlace(y2, u2, v2)
        assertTrue((y2[0].toInt() and 0xFF) > 100)
        assertTrue((u2[0].toInt() and 0xFF) < 128)
        assertTrue((v2[0].toInt() and 0xFF) > 128)

        // Every resolution preset has 16-aligned dimensions for hardware H.264 encoders
        net.felicianoej.kybercall.media.VideoResolutionPreset.entries.forEach { preset ->
            assertEquals(0, preset.shortEdge % 16)
            assertEquals(0, preset.longEdge % 16)
        }
    }

    @Test
    fun developerLogCodecQueriesAndRotatesFileUnderMaxSize() {
        val entries = listOf(
            net.felicianoej.kybercall.logging.KybercallLogEntry(
                id = 1,
                timestampMs = 1_700_000_001_000L,
                level = net.felicianoej.kybercall.logging.KybercallLogLevel.INFO,
                source = net.felicianoej.kybercall.logging.LogSource.RUST,
                tag = "kybercall_core::engine",
                message = "control conn id=4 closed: idle timeout"
            ),
            net.felicianoej.kybercall.logging.KybercallLogEntry(
                id = 2,
                timestampMs = 1_700_000_002_000L,
                level = net.felicianoej.kybercall.logging.KybercallLogLevel.ERROR,
                source = net.felicianoej.kybercall.logging.LogSource.ANDROID,
                tag = "KybercallVideo",
                message = "encoder reconfigure failed"
            ),
        )
        // Round-trip encode/decode
        val encoded = net.felicianoej.kybercall.logging.KybercallLogCodec.encodeLine(entries[0])
        val decoded = net.felicianoej.kybercall.logging.KybercallLogCodec.decodeLine(encoded, 1L)
        assertEquals(entries[0], decoded)

        // Query + source + level filtering
        val rustMatches = net.felicianoej.kybercall.logging.KybercallLogCodec.filterEntries(
            entries = entries,
            query = "timeout",
            levelFilter = net.felicianoej.kybercall.logging.KybercallLogLevel.INFO,
            sourceFilter = net.felicianoej.kybercall.logging.LogSource.RUST,
        )
        assertEquals(1, rustMatches.size)
        assertEquals(1L, rustMatches[0].id)

        // Rolling file trimmer caps size cleanly on line boundaries
        val tmp = java.io.File.createTempFile("kybercall-log-test-", ".log")
        try {
            val sb = StringBuilder()
            repeat(600) { idx ->
                sb.append(
                    net.felicianoej.kybercall.logging.KybercallLogCodec.encodeLine(
                        entries[0].copy(id = idx.toLong(), message = "entry-$idx-payload-padding-0123456789abcdef")
                    )
                ).append('\n')
            }
            tmp.writeText(sb.toString())
            assertTrue(tmp.length() > 36_000L)
            val after = net.felicianoej.kybercall.logging.KybercallLogCodec.trimFileToMaxBytes(tmp, 32L * 1024L)
            assertTrue(after <= 32L * 1024L)
            val lines = tmp.readLines()
            assertTrue(lines.isNotEmpty())
            assertTrue(net.felicianoej.kybercall.logging.KybercallLogCodec.decodeLine(lines.first(), 1L) != null)
            assertTrue(lines.last().contains("entry-599"))
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun themePaletteResolvesAllModesAccentsAndGlassTokens() {
        val defaultCfg = net.felicianoej.kybercall.ui.theme.KybercallThemeConfig()
        val darkTokens = net.felicianoej.kybercall.ui.theme.KybercallThemePalette.resolve(defaultCfg)
        assertEquals(false, darkTokens.isLight)
        assertEquals(net.felicianoej.kybercall.ui.theme.AccentPreset.EMERALD.primaryArgb, darkTokens.primaryArgb)

        val oledTokens = net.felicianoej.kybercall.ui.theme.KybercallThemePalette.resolve(
            defaultCfg.copy(surfaceMode = net.felicianoej.kybercall.ui.theme.SurfaceMode.OLED)
        )
        assertEquals(0xFF000000L, oledTokens.backgroundArgb)

        val lightTokens = net.felicianoej.kybercall.ui.theme.KybercallThemePalette.resolve(
            defaultCfg.copy(
                surfaceMode = net.felicianoej.kybercall.ui.theme.SurfaceMode.LIGHT,
                accentPreset = net.felicianoej.kybercall.ui.theme.AccentPreset.AMETHYST
            )
        )
        assertTrue(lightTokens.isLight)
        assertTrue(net.felicianoej.kybercall.ui.theme.KybercallThemePalette.relativeLuminance(lightTokens.backgroundArgb) > 0.85f)

        // Custom hue wraps cleanly and produces distinct colors at 0° (red) vs 120° (green) vs 240° (blue)
        val redCustom = net.felicianoej.kybercall.ui.theme.KybercallThemePalette.resolve(
            defaultCfg.copy(
                accentPreset = net.felicianoej.kybercall.ui.theme.AccentPreset.CUSTOM,
                customHueDegrees = 360f
            )
        )
        val blueCustom = net.felicianoej.kybercall.ui.theme.KybercallThemePalette.resolve(
            defaultCfg.copy(
                accentPreset = net.felicianoej.kybercall.ui.theme.AccentPreset.CUSTOM,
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
        val pitchBlackCfg = net.felicianoej.kybercall.ui.theme.KybercallThemeConfig(
            surfaceMode = net.felicianoej.kybercall.ui.theme.SurfaceMode.OLED,
            oledPitchBlack = true,
            accentPreset = net.felicianoej.kybercall.ui.theme.AccentPreset.OCEAN,
        )
        assertTrue(pitchBlackCfg.isPitchBlackOled)
        val pbTokens = net.felicianoej.kybercall.ui.theme.KybercallThemePalette.resolve(pitchBlackCfg)
        assertTrue(pbTokens.isPitchBlackOled)
        assertEquals(0xFF000000L, pbTokens.backgroundArgb)
        assertEquals(0xFF000000L, pbTokens.surfaceArgb)
        assertEquals(0xFF000000L, pbTokens.glassFillArgb)
        assertEquals(0xFF000000L, pbTokens.glassElevatedFillArgb)
        assertEquals(0x00000000L, pbTokens.glassSheenTopArgb)
        // High-contrast readable primary text, cool-gray secondary text, and visible box outlines
        assertTrue(net.felicianoej.kybercall.ui.theme.KybercallThemePalette.relativeLuminance(pbTokens.onSurfaceArgb) > 0.90f)
        assertTrue(net.felicianoej.kybercall.ui.theme.KybercallThemePalette.relativeLuminance(pbTokens.onSurfaceVariantArgb) > 0.55f)
        assertTrue(net.felicianoej.kybercall.ui.theme.KybercallThemePalette.relativeLuminance(pbTokens.outlineArgb) > 0.25f)
        assertTrue(net.felicianoej.kybercall.ui.theme.KybercallThemePalette.relativeLuminance(pbTokens.glassBorderTopArgb) > 0.30f)

        // Turning Pitch-Black off while staying on OLED restores frosted glass fill & sheen
        val glassOledCfg = pitchBlackCfg.copy(oledPitchBlack = false)
        assertEquals(false, glassOledCfg.isPitchBlackOled)
        val glassOledTokens = net.felicianoej.kybercall.ui.theme.KybercallThemePalette.resolve(glassOledCfg)
        assertEquals(false, glassOledTokens.isPitchBlackOled)
        assertEquals(0xFF000000L, glassOledTokens.backgroundArgb)
        assertTrue(glassOledTokens.surfaceArgb != 0xFF000000L)
        assertTrue(glassOledTokens.glassFillArgb != 0xFF000000L)
        assertTrue(glassOledTokens.glassSheenTopArgb != 0x00000000L)

        // Dark and Light modes never activate pitch-black override even when oledPitchBlack = true
        val darkTokens = net.felicianoej.kybercall.ui.theme.KybercallThemePalette.resolve(
            pitchBlackCfg.copy(surfaceMode = net.felicianoej.kybercall.ui.theme.SurfaceMode.DARK)
        )
        assertEquals(false, darkTokens.isPitchBlackOled)
    }

    @Test
    fun chatAttachmentHelpersFormatSizeDetectMimeAndSanitizeNames() {
        assertTrue(net.felicianoej.kybercall.ui.chat.ChatAttachmentHelpers.isImageMime("image/jpeg"))
        assertTrue(net.felicianoej.kybercall.ui.chat.ChatAttachmentHelpers.isImageMime("IMAGE/PNG"))
        assertEquals(false, net.felicianoej.kybercall.ui.chat.ChatAttachmentHelpers.isImageMime("application/pdf"))
        assertEquals(false, net.felicianoej.kybercall.ui.chat.ChatAttachmentHelpers.isImageMime(null))

        assertEquals("512 B", net.felicianoej.kybercall.ui.chat.ChatAttachmentHelpers.formatFileSize(512L))
        assertEquals("1.5 KB", net.felicianoej.kybercall.ui.chat.ChatAttachmentHelpers.formatFileSize(1536L))
        assertEquals("2.0 MB", net.felicianoej.kybercall.ui.chat.ChatAttachmentHelpers.formatFileSize(2L * 1024L * 1024L))

        assertEquals(
            "quarterly_report.pdf",
            net.felicianoej.kybercall.ui.chat.ChatAttachmentHelpers.sanitizeFileName("../quarterly:report.pdf")
        )
        assertEquals(
            "attachment.bin",
            net.felicianoej.kybercall.ui.chat.ChatAttachmentHelpers.sanitizeFileName("   ")
        )
    }

    @Test
    fun chatNotificationFormatHandlesTextAttachmentsIdsAndForegroundSuppression() {
        assertEquals(
            "Hello from cellular!",
            net.felicianoej.kybercall.telecom.ChatNotificationFormat.formatPreviewText("  Hello from cellular! ", null, null)
        )
        assertEquals(
            "\uD83D\uDCF7 Sent a photo",
            net.felicianoej.kybercall.telecom.ChatNotificationFormat.formatPreviewText("", "sunset.jpg", "image/jpeg")
        )
        assertEquals(
            "\uD83D\uDCF7 Look at this",
            net.felicianoej.kybercall.telecom.ChatNotificationFormat.formatPreviewText("Look at this", "sunset.jpg", "image/jpeg")
        )
        assertEquals(
            "\uD83D\uDCCE Sent specs.pdf",
            net.felicianoej.kybercall.telecom.ChatNotificationFormat.formatPreviewText("", "specs.pdf", "application/pdf")
        )
        assertEquals(
            "\uD83D\uDCCE specs.pdf · Please review",
            net.felicianoej.kybercall.telecom.ChatNotificationFormat.formatPreviewText("Please review", "specs.pdf", "application/pdf")
        )

        // Notification IDs are deterministic and never collide with call (4101) / reachability (4102) / summary (4999)
        val idA = net.felicianoej.kybercall.telecom.ChatNotificationFormat.notificationIdForPeer("peer-alpha")
        val idB = net.felicianoej.kybercall.telecom.ChatNotificationFormat.notificationIdForPeer("peer-beta")
        assertEquals(idA, net.felicianoej.kybercall.telecom.ChatNotificationFormat.notificationIdForPeer("peer-alpha"))
        assertTrue(idA >= 5_000 && idA < 60_000)
        assertTrue(idB >= 5_000 && idB < 60_000)

        // Notify in background (even if chat screen was last open!), notify on another screen or another peer,
        // suppress only when app is actively in foreground on that exact chat thread
        assertTrue(net.felicianoej.kybercall.telecom.ChatNotificationFormat.shouldNotify(false, "peer-a", "peer-a"))
        assertTrue(net.felicianoej.kybercall.telecom.ChatNotificationFormat.shouldNotify(true, null, "peer-a"))
        assertTrue(net.felicianoej.kybercall.telecom.ChatNotificationFormat.shouldNotify(true, "peer-b", "peer-a"))
        assertEquals(false, net.felicianoej.kybercall.telecom.ChatNotificationFormat.shouldNotify(true, "peer-a", "peer-a"))
    }

    @Test
    fun securityPolicyEvaluatorEnforcesLockTimeoutsFailedAttemptsAndInactivityWipe() {
        val base = net.felicianoej.kybercall.security.KybercallSecurityConfig(
            biometricLockEnabled = true,
            autoLockTimeoutSeconds = 60,
            maxFailedUnlocksBeforeWipe = 5,
            inactivityWipeDays = 7,
            lastUnlockedAtMs = 1_000_000L,
            lastBackgroundedAtMs = 1_010_000L,
        )
        assertTrue(net.felicianoej.kybercall.security.SecurityPolicyEvaluator.shouldLockOnColdStart(base))
        // 30s elapsed < 60s timeout -> stay unlocked
        assertEquals(false, net.felicianoej.kybercall.security.SecurityPolicyEvaluator.shouldLockOnResume(base, 1_040_000L))
        // 60s elapsed >= 60s timeout -> lock
        assertTrue(net.felicianoej.kybercall.security.SecurityPolicyEvaluator.shouldLockOnResume(base, 1_070_000L))
        // Immediate timeout (0s) always locks on resume
        assertTrue(
            net.felicianoej.kybercall.security.SecurityPolicyEvaluator.shouldLockOnResume(
                base.copy(autoLockTimeoutSeconds = 0),
                1_010_001L
            )
        )
        assertEquals("Immediate", net.felicianoej.kybercall.security.SecurityPolicyEvaluator.formatAutoLockLabel(0))
        assertEquals("30s", net.felicianoej.kybercall.security.SecurityPolicyEvaluator.formatAutoLockLabel(30))
        assertEquals("5 min", net.felicianoej.kybercall.security.SecurityPolicyEvaluator.formatAutoLockLabel(300))

        // Failed unlock wipe threshold
        assertEquals(false, net.felicianoej.kybercall.security.SecurityPolicyEvaluator.shouldAutoWipeForFailedUnlocks(base, 4))
        assertTrue(net.felicianoej.kybercall.security.SecurityPolicyEvaluator.shouldAutoWipeForFailedUnlocks(base, 5))
        assertEquals(
            false,
            net.felicianoej.kybercall.security.SecurityPolicyEvaluator.shouldAutoWipeForFailedUnlocks(
                base.copy(maxFailedUnlocksBeforeWipe = 0),
                99
            )
        )

        // Inactivity dead-man switch (7 days)
        val sevenDaysMs = 7L * 24L * 60L * 60L * 1_000L
        assertEquals(
            false,
            net.felicianoej.kybercall.security.SecurityPolicyEvaluator.shouldAutoWipeForInactivity(
                base,
                1_010_000L + sevenDaysMs - 1L
            )
        )
        assertTrue(
            net.felicianoej.kybercall.security.SecurityPolicyEvaluator.shouldAutoWipeForInactivity(
                base,
                1_010_000L + sevenDaysMs
            )
        )

        // Forensic file shredder deletes regular files & nested directories completely
        val tmpDir = java.io.File(System.getProperty("java.io.tmpdir"), "kybercall-shred-test-${System.nanoTime()}")
        tmpDir.mkdirs()
        val secretFile = java.io.File(tmpDir, "vault.sqlite")
        secretFile.writeBytes(ByteArray(4096) { 0x5A.toByte() })
        assertTrue(secretFile.exists())
        net.felicianoej.kybercall.security.KybercallSelfDestruct.secureOverwriteAndDelete(tmpDir)
        assertEquals(false, secretFile.exists())
        assertEquals(false, tmpDir.exists())
    }

    @Test
    fun voiceNoteHelpersAndGroupNotificationIdsAreWellFormed() {
        assertTrue(net.felicianoej.kybercall.ui.chat.ChatAttachmentHelpers.isAudioMime("audio/mp4"))
        assertTrue(net.felicianoej.kybercall.ui.chat.ChatAttachmentHelpers.isAudioMime("AUDIO/OGG"))
        assertEquals(false, net.felicianoej.kybercall.ui.chat.ChatAttachmentHelpers.isAudioMime("image/jpeg"))
        assertEquals("0:00", net.felicianoej.kybercall.ui.chat.ChatAttachmentHelpers.formatDurationMs(0L))
        assertEquals("0:15", net.felicianoej.kybercall.ui.chat.ChatAttachmentHelpers.formatDurationMs(14_600L))
        assertEquals("2:05", net.felicianoej.kybercall.ui.chat.ChatAttachmentHelpers.formatDurationMs(125_000L))

        assertEquals(
            "\uD83C\uDF99\uFE0F Voice note (0:14)",
            net.felicianoej.kybercall.telecom.ChatNotificationFormat.formatPreviewText(
                body = "",
                attachmentName = "voice_note.m4a",
                attachmentMime = "audio/mp4",
                voiceDurationMs = 14_200,
            )
        )

        val gid = net.felicianoej.kybercall.telecom.ChatNotificationFormat.notificationIdForGroup("group-ops-1")
        val pid = net.felicianoej.kybercall.telecom.ChatNotificationFormat.notificationIdForPeer("group-ops-1")
        assertTrue(gid >= 65_000 && gid < 120_000)
        assertTrue(gid != pid)
    }

    @Test
    fun callWindowPolicyKeepsScreenOnForVideoCallsAndAllowsSleepForVoiceOnly() {
        // Idle / null / ending never keep screen awake or show over lockscreen
        assertEquals(false, CallWindowPolicy.shouldKeepScreenOn(null, true, true, true))
        assertEquals(false, CallWindowPolicy.shouldKeepScreenOn(uniffi.kybercall_ffi.FfiCallPhase.IDLE, true, true, true))
        assertEquals(false, CallWindowPolicy.shouldKeepScreenOn(uniffi.kybercall_ffi.FfiCallPhase.ENDING, true, true, true))
        assertEquals(false, CallWindowPolicy.shouldShowOverLockScreen(null))
        assertEquals(false, CallWindowPolicy.shouldShowOverLockScreen(uniffi.kybercall_ffi.FfiCallPhase.IDLE))

        // Active / dialing / ringing / connecting video calls keep screen on (even if local camera muted)
        assertTrue(CallWindowPolicy.shouldKeepScreenOn(uniffi.kybercall_ffi.FfiCallPhase.DIALING, true, true, false))
        assertTrue(CallWindowPolicy.shouldKeepScreenOn(uniffi.kybercall_ffi.FfiCallPhase.RINGING, true, false, false))
        assertTrue(CallWindowPolicy.shouldKeepScreenOn(uniffi.kybercall_ffi.FfiCallPhase.CONNECTING_MEDIA, true, true, true))
        assertTrue(CallWindowPolicy.shouldKeepScreenOn(uniffi.kybercall_ffi.FfiCallPhase.ACTIVE, true, false, true))
        assertTrue(CallWindowPolicy.shouldShowOverLockScreen(uniffi.kybercall_ffi.FfiCallPhase.ACTIVE))

        // Voice-only calls let screen turn off naturally while still allowing lockscreen visibility
        assertEquals(false, CallWindowPolicy.shouldKeepScreenOn(uniffi.kybercall_ffi.FfiCallPhase.ACTIVE, false, false, false))
        assertTrue(CallWindowPolicy.shouldShowOverLockScreen(uniffi.kybercall_ffi.FfiCallPhase.ACTIVE))
    }

    @Test
    fun mediaPolicyEvaluatorResolvesPeerHintsAndAutoDownloadThresholds() {
        val eval = net.felicianoej.kybercall.media.MediaPolicyEvaluator
        val std = net.felicianoej.kybercall.media.PhotoSendQuality.STANDARD
        val hd = net.felicianoej.kybercall.media.PhotoSendQuality.HIGH
        val orig = net.felicianoej.kybercall.media.PhotoSendQuality.ORIGINAL

        // Respect peer hints OFF -> always preserves local default
        val ignored = eval.resolveEffectivePhotoQuality(orig, peerWireHint = 1, respectPeerHint = false)
        assertEquals(orig, ignored.quality)
        assertEquals(false, ignored.influencedByPeerHint)
        assertNull(ignored.hintBanner)

        // Peer prefers Standard (1) -> downshifts HD/Original to Standard
        val downToStd = eval.resolveEffectivePhotoQuality(orig, peerWireHint = 1, respectPeerHint = true)
        assertEquals(std, downToStd.quality)
        assertTrue(downToStd.influencedByPeerHint)

        // Peer prefers HD (2) -> caps Original at HD, leaves Standard intact
        val capHd = eval.resolveEffectivePhotoQuality(orig, peerWireHint = 2, respectPeerHint = true)
        assertEquals(hd, capHd.quality)
        assertTrue(capHd.influencedByPeerHint)
        val keepStd = eval.resolveEffectivePhotoQuality(std, peerWireHint = 2, respectPeerHint = true)
        assertEquals(std, keepStd.quality)
        assertEquals(false, keepStd.influencedByPeerHint)

        // Peer prefers Original (3) -> upgrades Standard/HD to Original
        val upOrig = eval.resolveEffectivePhotoQuality(std, peerWireHint = 3, respectPeerHint = true)
        assertEquals(orig, upOrig.quality)
        assertTrue(upOrig.influencedByPeerHint)

        // Wi-Fi vs Cellular auto-download policy
        val cfg = net.felicianoej.kybercall.media.KybercallMediaConfig(
            autoDownloadWifiMb = 25,
            autoDownloadCellularMb = 5,
        )
        val mb = 1024L * 1024L
        assertTrue(eval.shouldAutoDownload(25L * mb, isUnmeteredWifi = true, config = cfg))
        assertEquals(false, eval.shouldAutoDownload(26L * mb, isUnmeteredWifi = true, config = cfg))
        assertTrue(eval.shouldAutoDownload(5L * mb, isUnmeteredWifi = false, config = cfg))
        assertEquals(false, eval.shouldAutoDownload(6L * mb, isUnmeteredWifi = false, config = cfg))
        // Limit = 0 means Always ask
        assertEquals(
            false,
            eval.shouldAutoDownload(1024L, isUnmeteredWifi = false, config = cfg.copy(autoDownloadCellularMb = 0))
        )
        assertEquals("Always ask", eval.formatAutoDownloadLabel(0))
        assertEquals("Up to 25 MB", eval.formatAutoDownloadLabel(25))
    }

    @Test
    fun jpegExifStripperRemovesApp1App13ComLosslesslyWhilePreservingPixelsAndIcc() {
        fun seg(markerByte: Int, payload: ByteArray): ByteArray {
            val len = payload.size + 2
            return byteArrayOf(
                0xFF.toByte(),
                markerByte.toByte(),
                ((len ushr 8) and 0xFF).toByte(),
                (len and 0xFF).toByte(),
            ) + payload
        }

        val soi = byteArrayOf(0xFF.toByte(), 0xD8.toByte())
        val app0 = seg(0xE0, byteArrayOf(0x4A, 0x46, 0x49, 0x46, 0x00)) // JFIF (keep)
        val app1Exif = seg(0xE1, "Exif\u0000\u0000GPS=37.42,-122.08".toByteArray()) // EXIF (strip)
        val app2Icc = seg(0xE2, "ICC_PROFILE".toByteArray()) // ICC color profile (keep)
        val app13Iptc = seg(0xED, "Photoshop 3.0".toByteArray()) // IPTC (strip)
        val com = seg(0xFE, "Secret camera note".toByteArray()) // Comment (strip)
        val sosAndScan = byteArrayOf(
            0xFF.toByte(), 0xDA.toByte(),
            0x00, 0x08, 0x01, 0x01, 0x00, 0x00, 0x3F, 0x00,
            0x11, 0x22, 0x33, 0x44, 0x55,
            0xFF.toByte(), 0xD9.toByte(),
        )

        val fullJpeg = soi + app0 + app1Exif + app2Icc + app13Iptc + com + sosAndScan
        val stripped = net.felicianoej.kybercall.media.JpegExifStripper.stripLossless(fullJpeg)
        val expected = soi + app0 + app2Icc + sosAndScan

        assertTrue(expected.contentEquals(stripped))
        val text = String(stripped, Charsets.ISO_8859_1)
        assertEquals(false, text.contains("GPS="))
        assertEquals(false, text.contains("Photoshop"))
        assertEquals(false, text.contains("Secret camera"))
        assertTrue(text.contains("ICC_PROFILE"))

        // Non-JPEG payloads (e.g. PNG header) are returned completely untouched
        val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x01, 0x02)
        assertTrue(pngBytes.contentEquals(net.felicianoej.kybercall.media.JpegExifStripper.stripLossless(pngBytes)))
    }

    @Test
    fun legalMarkdownParserHandlesSectionsTablesAndInlineFormatting() {
        val sample = """
            # Kybercall Privacy Policy

            **Effective Date:** Dec 30, 2026

            ---

            ## 1. Zero Collection
            We collect **nothing** via `net.felicianoej.kybercall`.
            - No [Firebase](https://example.org) :x:
            1. Full E2EE :white_check_mark:

            ## 2. Permissions
            | Permission | Purpose |
            | :--- | :--- |
            | `CAMERA` | Video calls |
        """.trimIndent()

        val parsed = net.felicianoej.kybercall.ui.settings.LegalMarkdownParser.parse(sample, "Fallback")
        assertEquals("Kybercall Privacy Policy", parsed.title)
        assertEquals(3, parsed.sections.size)
        assertEquals("1. Zero Collection", parsed.sections[1].heading)
        assertTrue(parsed.sections[1].blocks.any { it.text.contains("We collect nothing via net.felicianoej.kybercall.") })
        assertTrue(parsed.sections[1].blocks.any { it.text.contains("No Firebase (https://example.org) ✗") })
        assertTrue(parsed.sections[1].blocks.any { it.text.contains("1. Full E2EE ✓") })
        assertEquals("2. Permissions", parsed.sections[2].heading)
        assertEquals(1, parsed.sections[2].blocks.size)
        assertEquals("CAMERA — Video calls", parsed.sections[2].blocks[0].text)

        assertEquals(
            net.felicianoej.kybercall.ui.settings.LegalDocumentType.TERMS,
            net.felicianoej.kybercall.ui.settings.LegalDocumentType.fromRouteKey("terms")
        )
        assertEquals(
            net.felicianoej.kybercall.ui.settings.LegalDocumentType.PRIVACY,
            net.felicianoej.kybercall.ui.settings.LegalDocumentType.fromRouteKey("unknown")
        )
    }
}
