package net.felicianoej.kybercall.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Gavel
import androidx.compose.material.icons.filled.PrivacyTip
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.felicianoej.kybercall.ui.theme.LocalKybercallGlassStyle
import net.felicianoej.kybercall.ui.theme.KybercallGlassCard
import net.felicianoej.kybercall.ui.theme.kybercallGlassTopBarColors

enum class LegalDocumentType(
    val routeKey: String,
    val title: String,
    val shortLabel: String,
    val assetPath: String,
    val icon: ImageVector,
) {
    PRIVACY(
        routeKey = "privacy",
        title = "Privacy Policy",
        shortLabel = "Privacy",
        assetPath = "legal/PRIVACY_POLICY.md",
        icon = Icons.Default.PrivacyTip,
    ),
    TERMS(
        routeKey = "terms",
        title = "Terms of Use",
        shortLabel = "Terms",
        assetPath = "legal/TERMS_OF_USE.md",
        icon = Icons.Default.Gavel,
    ),
    VALUES(
        routeKey = "values",
        title = "Our Values",
        shortLabel = "Values",
        assetPath = "legal/VALUES.md",
        icon = Icons.Default.VerifiedUser,
    ),
    SECURITY(
        routeKey = "security",
        title = "Security Policy",
        shortLabel = "Security",
        assetPath = "legal/SECURITY.md",
        icon = Icons.Default.Security,
    );

    companion object {
        fun fromRouteKey(key: String?): LegalDocumentType =
            entries.firstOrNull { it.routeKey.equals(key, ignoreCase = true) } ?: PRIVACY
    }
}

enum class LegalBlockKind {
    SUBHEADING,
    PARAGRAPH,
    BULLET,
    TABLE_ROW,
}

data class LegalInlineSpan(
    val start: Int,
    val end: Int,
    val bold: Boolean = false,
    val code: Boolean = false,
)

data class LegalTextBlock(
    val kind: LegalBlockKind,
    val text: String,
    val spans: List<LegalInlineSpan> = emptyList(),
)

data class LegalSectionCard(
    val heading: String?,
    val blocks: List<LegalTextBlock>,
)

data class ParsedLegalDocument(
    val title: String,
    val sections: List<LegalSectionCard>,
)

/**
 * Pure-Kotlin lightweight Markdown parser for Kybercall's bundled offline legal/policy docs
 * (`PRIVACY_POLICY.md`, `TERMS_OF_USE.md`, `VALUES.md`, `SECURITY.md`). JVM unit-tested.
 */
object LegalMarkdownParser {

    private val LINK_REGEX = Regex("""\[([^]]+)]\(([^)]+)\)""")
    private val NUMBERED_REGEX = Regex("""^(\d+)\.\s+(.*)$""")
    private val TABLE_SEP_REGEX = Regex("""^\|?[\s:\-|]+\|?$""")

    fun parse(markdown: String, fallbackTitle: String): ParsedLegalDocument {
        var docTitle = fallbackTitle
        val sections = mutableListOf<LegalSectionCard>()
        var currentHeading: String? = null
        var currentBlocks = mutableListOf<LegalTextBlock>()
        val paragraphBuf = mutableListOf<String>()
        var tableHeaders: List<String>? = null

        fun flushParagraph() {
            if (paragraphBuf.isNotEmpty()) {
                val joined = paragraphBuf.joinToString(" ").trim()
                if (joined.isNotEmpty()) {
                    val (clean, spans) = parseInline(joined)
                    currentBlocks.add(LegalTextBlock(LegalBlockKind.PARAGRAPH, clean, spans))
                }
                paragraphBuf.clear()
            }
        }

        fun flushSection() {
            flushParagraph()
            tableHeaders = null
            if (currentHeading != null || currentBlocks.isNotEmpty()) {
                sections.add(LegalSectionCard(currentHeading, currentBlocks.toList()))
                currentBlocks = mutableListOf()
            }
        }

        for (rawLine in markdown.lines()) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) {
                flushParagraph()
                tableHeaders = null
                continue
            }
            if (trimmed == "---" || trimmed == "***") {
                flushParagraph()
                tableHeaders = null
                continue
            }
            if (trimmed.startsWith("# ") && !trimmed.startsWith("## ")) {
                docTitle = stripInlineRaw(trimmed.removePrefix("# ").trim())
                continue
            }
            if (trimmed.startsWith("## ")) {
                flushSection()
                currentHeading = stripInlineRaw(trimmed.removePrefix("## ").trim())
                continue
            }
            if (trimmed.startsWith("### ")) {
                flushParagraph()
                tableHeaders = null
                val (clean, spans) = parseInline(trimmed.removePrefix("### ").trim())
                currentBlocks.add(LegalTextBlock(LegalBlockKind.SUBHEADING, clean, spans))
                continue
            }
            if (trimmed.startsWith("|")) {
                flushParagraph()
                if (TABLE_SEP_REGEX.matches(trimmed) && trimmed.contains("-")) {
                    continue
                }
                val cells = trimmed
                    .removePrefix("|")
                    .removeSuffix("|")
                    .split("|")
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                if (cells.isEmpty()) continue
                if (tableHeaders == null) {
                    tableHeaders = cells
                } else {
                    val formatted = if (cells.size >= 2) {
                        "**${cells[0]}** — ${cells.drop(1).joinToString(" · ")}"
                    } else {
                        cells.joinToString(" · ")
                    }
                    val (clean, spans) = parseInline(formatted)
                    currentBlocks.add(LegalTextBlock(LegalBlockKind.TABLE_ROW, clean, spans))
                }
                continue
            }
            tableHeaders = null
            if (trimmed.startsWith("- ") || trimmed.startsWith("* ")) {
                flushParagraph()
                val (clean, spans) = parseInline(trimmed.drop(2).trim())
                currentBlocks.add(LegalTextBlock(LegalBlockKind.BULLET, "• $clean", shiftSpans(spans, 2)))
                continue
            }
            val numMatch = NUMBERED_REGEX.matchEntire(trimmed)
            if (numMatch != null) {
                flushParagraph()
                val prefix = "${numMatch.groupValues[1]}. "
                val (clean, spans) = parseInline(numMatch.groupValues[2].trim())
                currentBlocks.add(LegalTextBlock(LegalBlockKind.BULLET, prefix + clean, shiftSpans(spans, prefix.length)))
                continue
            }
            val cleanLine = if (trimmed.startsWith(">")) trimmed.removePrefix(">").trim() else trimmed
            paragraphBuf.add(cleanLine)
        }
        flushSection()

        return ParsedLegalDocument(
            title = docTitle,
            sections = sections,
        )
    }

    internal fun parseInline(input: String): Pair<String, List<LegalInlineSpan>> {
        val normalized = input
            .replace(":white_check_mark:", "✓")
            .replace(":x:", "✗")
            .replace("\\$", "$")
            .let { text ->
                LINK_REGEX.replace(text) { m ->
                    val label = m.groupValues[1]
                    val url = m.groupValues[2]
                    if (url.startsWith("http://") || url.startsWith("https://")) {
                        if (label.contains(url)) label else "$label ($url)"
                    } else {
                        label
                    }
                }
            }

        val sb = StringBuilder(normalized.length)
        val spans = mutableListOf<LegalInlineSpan>()
        var i = 0
        while (i < normalized.length) {
            if (i + 1 < normalized.length && normalized[i] == '*' && normalized[i + 1] == '*') {
                val close = normalized.indexOf("**", i + 2)
                if (close != -1) {
                    val start = sb.length
                    val inner = normalized.substring(i + 2, close).replace("`", "")
                    sb.append(inner)
                    if (sb.length > start) {
                        spans.add(LegalInlineSpan(start, sb.length, bold = true))
                    }
                    i = close + 2
                    continue
                }
            }
            if (normalized[i] == '`') {
                val close = normalized.indexOf('`', i + 1)
                if (close != -1) {
                    val start = sb.length
                    sb.append(normalized.substring(i + 1, close))
                    if (sb.length > start) {
                        spans.add(LegalInlineSpan(start, sb.length, code = true))
                    }
                    i = close + 1
                    continue
                }
            }
            if (normalized[i] == '*') {
                val close = normalized.indexOf('*', i + 1)
                if (close != -1 && close > i + 1) {
                    sb.append(normalized.substring(i + 1, close))
                    i = close + 1
                    continue
                }
            }
            sb.append(normalized[i])
            i++
        }
        return sb.toString() to spans
    }

    private fun stripInlineRaw(text: String): String = parseInline(text).first

    private fun shiftSpans(spans: List<LegalInlineSpan>, offset: Int): List<LegalInlineSpan> =
        spans.map { it.copy(start = it.start + offset, end = it.end + offset) }
}

private fun LegalTextBlock.toAnnotatedString(codeColor: Color): AnnotatedString = buildAnnotatedString {
    append(text)
    for (span in spans) {
        val safeStart = span.start.coerceIn(0, text.length)
        val safeEnd = span.end.coerceIn(safeStart, text.length)
        if (safeEnd > safeStart) {
            addStyle(
                style = SpanStyle(
                    fontWeight = if (span.bold) FontWeight.SemiBold else null,
                    fontFamily = if (span.code) FontFamily.Monospace else null,
                    color = if (span.code) codeColor else Color.Unspecified,
                ),
                start = safeStart,
                end = safeEnd,
            )
        }
    }
}

/**
 * 100% offline viewer for Kybercall's Privacy Policy, Terms of Use, Values, and Security Policy,
 * bundled directly from the repository root markdown files at Gradle build time.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LegalDocumentsScreen(
    initialDocument: LegalDocumentType = LegalDocumentType.PRIVACY,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val glass = LocalKybercallGlassStyle.current
    val docs = LegalDocumentType.entries
    var selectedIdx by remember(initialDocument) {
        mutableIntStateOf(docs.indexOf(initialDocument).coerceAtLeast(0))
    }
    val activeDoc = docs[selectedIdx]
    var parsedDoc by remember(activeDoc) { mutableStateOf<ParsedLegalDocument?>(null) }
    val scrollState = rememberScrollState()

    LaunchedEffect(activeDoc) {
        scrollState.scrollTo(0)
        parsedDoc = withContext(Dispatchers.IO) {
            val raw = runCatching {
                context.assets.open(activeDoc.assetPath).bufferedReader().use { it.readText() }
            }.getOrElse {
                "# ${activeDoc.title}\n\nDocument asset unavailable in this build."
            }
            LegalMarkdownParser.parse(raw, activeDoc.title)
        }
    }

    Scaffold(
        containerColor = Color.Transparent,
        contentColor = cs.onBackground,
        topBar = {
            TopAppBar(
                colors = kybercallGlassTopBarColors(),
                title = {
                    Column {
                        Text(activeDoc.title)
                        Text(
                            text = "Bundled offline · net.felicianoej.kybercall",
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.primary
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            TabRow(
                selectedTabIndex = selectedIdx,
                containerColor = when {
                    glass.isPitchBlackOled -> Color.Black
                    glass.enabled -> glass.barFill.copy(alpha = glass.barFill.alpha * 0.72f)
                    else -> cs.surface
                }
            ) {
                docs.forEachIndexed { idx, doc ->
                    Tab(
                        selected = selectedIdx == idx,
                        onClick = { selectedIdx = idx },
                        text = { Text(doc.shortLabel, maxLines = 1) }
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(scrollState)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                val loaded = parsedDoc
                if (loaded != null) {
                    loaded.sections.forEach { section ->
                        KybercallGlassCard(
                            shape = RoundedCornerShape(18.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (!section.heading.isNullOrBlank()) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Icon(
                                            imageVector = activeDoc.icon,
                                            contentDescription = null,
                                            tint = cs.primary
                                        )
                                        Text(
                                            text = section.heading,
                                            style = MaterialTheme.typography.titleMedium,
                                            color = cs.primary
                                        )
                                    }
                                }
                                section.blocks.forEach { block ->
                                    when (block.kind) {
                                        LegalBlockKind.SUBHEADING -> {
                                            Text(
                                                text = block.toAnnotatedString(cs.secondary),
                                                style = MaterialTheme.typography.titleSmall,
                                                color = cs.secondary,
                                                modifier = Modifier.padding(top = 4.dp)
                                            )
                                        }
                                        LegalBlockKind.PARAGRAPH -> {
                                            Text(
                                                text = block.toAnnotatedString(cs.secondary),
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = cs.onSurface
                                            )
                                        }
                                        LegalBlockKind.BULLET, LegalBlockKind.TABLE_ROW -> {
                                            Text(
                                                text = block.toAnnotatedString(cs.secondary),
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = cs.onSurface,
                                                modifier = Modifier.padding(start = 6.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
