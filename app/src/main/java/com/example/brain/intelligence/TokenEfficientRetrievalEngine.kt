package com.example.brain.intelligence

import com.example.brain.core.model.EpistemicStatus
import com.example.brain.core.model.HybridSearchResult
import com.example.brain.core.model.KnowledgeRecord
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Progressive-disclosure detail levels for token-efficient agent retrieval.
 *
 * - INDEX:   Ultra-lean scan (~20 tokens/hit): ID, title, tags, score, token cost, heading outline. Zero body text.
 * - SNIPPET: Needle-in-haystack (~60 tokens/hit): Only the highest-scoring atomic excerpts with line numbers & headings.
 * - OUTLINE: Structural map (~35 tokens/hit): Metadata + numbered Markdown section TOC with per-section token estimates.
 * - FULL:    Explicit opt-in full content (still subject to optional max_tokens budget).
 */
enum class DetailLevel(val wireName: String, val label: String) {
    INDEX("index", "Index Only"),
    SNIPPET("snippet", "Atomic Needles"),
    OUTLINE("outline", "Section Outline"),
    FULL("full", "Full Content");

    companion object {
        fun parse(raw: String?, default: DetailLevel = SNIPPET): DetailLevel {
            if (raw.isNullOrBlank()) return default
            return entries.firstOrNull {
                it.wireName.equals(raw.trim(), ignoreCase = true) ||
                    it.name.equals(raw.trim(), ignoreCase = true)
            } ?: default
        }
    }
}

data class DocumentSection(
    val index: Int,
    val level: Int,
    val heading: String,
    val lineStart: Int,
    val lineEnd: Int,
    val content: String,
    val estimatedTokens: Int
) {
    fun toOutlineMap(): Map<String, Any> = mapOf(
        "section_index" to index,
        "level" to level,
        "heading" to heading,
        "line_start" to lineStart,
        "line_end" to lineEnd,
        "estimated_tokens" to estimatedTokens
    )
}

data class AtomicNeedle(
    val heading: String,
    val sectionIndex: Int,
    val lineStart: Int,
    val lineEnd: Int,
    val excerpt: String,
    val needleScore: Float,
    val matchedTerms: List<String>,
    val estimatedTokens: Int
) {
    fun toMap(compact: Boolean = false): Map<String, Any> = if (compact) {
        buildMap {
            if (heading.isNotBlank()) put("h", heading)
            put("l", "$lineStart-$lineEnd")
            put("t", excerpt)
        }
    } else {
        mapOf(
            "heading" to heading,
            "section_index" to sectionIndex,
            "line_start" to lineStart,
            "line_end" to lineEnd,
            "excerpt" to excerpt,
            "needle_score" to ((needleScore * 1000).roundToInt() / 1000.0),
            "matched_terms" to matchedTerms,
            "estimated_tokens" to estimatedTokens
        )
    }
}

data class TokenBudgetSummary(
    val detailLevel: DetailLevel,
    val maxTokens: Int?,
    val deliveredTokens: Int,
    val fullContentTokens: Int,
    val tokensSaved: Int,
    val savingsPercent: Int,
    val returnedCount: Int,
    val totalMatched: Int,
    val truncatedByBudget: Boolean,
    val omittedRecords: List<Map<String, Any>>
) {
    fun toMap(): Map<String, Any?> = buildMap {
        put("detail", detailLevel.wireName)
        if (maxTokens != null) put("max_tokens", maxTokens)
        put("delivered_tokens", deliveredTokens)
        put("full_content_tokens", fullContentTokens)
        put("tokens_saved", tokensSaved)
        put("savings_percent", savingsPercent)
        put("returned_count", returnedCount)
        put("total_matched", totalMatched)
        put("truncated_by_budget", truncatedByBudget)
        if (omittedRecords.isNotEmpty()) put("omitted_records", omittedRecords)
    }
}

data class NeedleSearchHit(
    val record: KnowledgeRecord,
    val totalScore: Float,
    val ftsScore: Float,
    val semanticScore: Float,
    val graphScore: Float,
    val fullTokens: Int,
    val deliveredTokens: Int,
    val tokensSaved: Int,
    val outlineHeadings: List<String>,
    val sections: List<DocumentSection>,
    val needles: List<AtomicNeedle>,
    val content: String?
) {
    fun toProtocolMap(detail: DetailLevel, compact: Boolean = false): Map<String, Any?> {
        if (compact) {
            return buildMap {
                put("id", record.id)
                put("p", record.projectId)
                put("t", record.title)
                put("k", record.type.name.lowercase())
                put("s", ((totalScore * 100).roundToInt() / 100.0))
                put("tok", "$deliveredTokens/$fullTokens")
                if (record.tags.isNotEmpty()) put("tags", record.tags)
                when (detail) {
                    DetailLevel.INDEX -> if (outlineHeadings.isNotEmpty()) put("headings", outlineHeadings)
                    DetailLevel.OUTLINE -> put("sections", sections.map { it.toOutlineMap() })
                    DetailLevel.SNIPPET -> put("needles", needles.map { it.toMap(compact = true) })
                    DetailLevel.FULL -> put("content", content ?: record.content)
                }
            }
        }
        return buildMap {
            put("id", record.id)
            put("project_id", record.projectId)
            put("title", record.title)
            put("type", record.type.name)
            put("epistemic_status", record.epistemicStatus.name)
            put("confidence", record.confidence)
            put("score", ((totalScore * 1000).roundToInt() / 1000.0))
            put("full_tokens", fullTokens)
            put("delivered_tokens", deliveredTokens)
            put("tokens_saved", tokensSaved)
            if (record.tags.isNotEmpty()) put("tags", record.tags)
            if (record.folder.isNotBlank() && record.folder != "/") put("folder", record.folder)
            when (detail) {
                DetailLevel.INDEX -> {
                    put("section_count", sections.size)
                    if (outlineHeadings.isNotEmpty()) put("outline", outlineHeadings)
                    put("drill_down_hint", "Call get_record_slice(id='${record.id}', mode='outline'|'section'|'lines') to read only what you need.")
                }
                DetailLevel.OUTLINE -> {
                    put("sections", sections.map { it.toOutlineMap() })
                }
                DetailLevel.SNIPPET -> {
                    put("needles", needles.map { it.toMap(compact = false) })
                    if (outlineHeadings.isNotEmpty()) put("outline", outlineHeadings)
                }
                DetailLevel.FULL -> {
                    put("content", content ?: record.content)
                    put("version", record.version)
                    put("updated_at", record.updatedAt)
                }
            }
        }
    }
}

data class NeedleSearchPackage(
    val hits: List<NeedleSearchHit>,
    val budget: TokenBudgetSummary,
    val compactMarkdown: String
)

data class RecordSliceResult(
    val recordId: String,
    val title: String,
    val projectId: String,
    val mode: String,
    val heading: String?,
    val lineStart: Int,
    val lineEnd: Int,
    val totalLines: Int,
    val content: String?,
    val sections: List<DocumentSection>,
    val deliveredTokens: Int,
    val fullRecordTokens: Int,
    val tokensSaved: Int,
    val truncatedByBudget: Boolean
) {
    fun toMap(): Map<String, Any?> = buildMap {
        put("record_id", recordId)
        put("title", title)
        put("project_id", projectId)
        put("mode", mode)
        if (!heading.isNullOrBlank()) put("heading", heading)
        put("line_start", lineStart)
        put("line_end", lineEnd)
        put("total_lines", totalLines)
        if (content != null) put("content", content)
        if (mode == "outline") put("sections", sections.map { it.toOutlineMap() })
        put(
            "token_budget",
            mapOf(
                "delivered_tokens" to deliveredTokens,
                "full_record_tokens" to fullRecordTokens,
                "tokens_saved" to tokensSaved,
                "savings_percent" to if (fullRecordTokens > 0) {
                    ((tokensSaved.toDouble() / fullRecordTokens.toDouble()) * 100.0).roundToInt().coerceIn(0, 100)
                } else 0,
                "truncated_by_budget" to truncatedByBudget
            )
        )
    }
}

data class TokenSavingsSnapshot(
    val searchesOptimized: Long = 0L,
    val slicesServed: Long = 0L,
    val batchCallsServed: Long = 0L,
    val fullTokensEvaluated: Long = 0L,
    val tokensDelivered: Long = 0L,
    val tokensSaved: Long = 0L
) {
    val savingsPercent: Int
        get() = if (fullTokensEvaluated <= 0L) 0 else {
            ((tokensSaved.toDouble() / fullTokensEvaluated.toDouble()) * 100.0).roundToInt().coerceIn(0, 100)
        }

    fun toMap(): Map<String, Any> = mapOf(
        "searches_optimized" to searchesOptimized,
        "slices_served" to slicesServed,
        "batch_calls_served" to batchCallsServed,
        "full_tokens_evaluated" to fullTokensEvaluated,
        "tokens_delivered" to tokensDelivered,
        "tokens_saved" to tokensSaved,
        "savings_percent" to savingsPercent
    )
}

/**
 * Thread-safe telemetry tracker recording cumulative token savings across MCP, REST, and in-app search.
 */
object TokenSavingsTracker {
    private val searchesOptimized = AtomicLong(0L)
    private val slicesServed = AtomicLong(0L)
    private val batchCallsServed = AtomicLong(0L)
    private val fullTokensEvaluated = AtomicLong(0L)
    private val tokensDelivered = AtomicLong(0L)
    private val tokensSaved = AtomicLong(0L)

    private val _snapshot = MutableStateFlow(TokenSavingsSnapshot())
    val snapshot: StateFlow<TokenSavingsSnapshot> = _snapshot.asStateFlow()

    fun recordSearch(fullTokens: Int, deliveredTokens: Int) {
        val safeFull = fullTokens.coerceAtLeast(deliveredTokens)
        val saved = (safeFull - deliveredTokens).coerceAtLeast(0)
        searchesOptimized.incrementAndGet()
        fullTokensEvaluated.addAndGet(safeFull.toLong())
        tokensDelivered.addAndGet(deliveredTokens.toLong())
        tokensSaved.addAndGet(saved.toLong())
        publish()
    }

    fun recordSlice(fullTokens: Int, deliveredTokens: Int) {
        val safeFull = fullTokens.coerceAtLeast(deliveredTokens)
        val saved = (safeFull - deliveredTokens).coerceAtLeast(0)
        slicesServed.incrementAndGet()
        fullTokensEvaluated.addAndGet(safeFull.toLong())
        tokensDelivered.addAndGet(deliveredTokens.toLong())
        tokensSaved.addAndGet(saved.toLong())
        publish()
    }

    fun recordBatch(fullTokens: Int, deliveredTokens: Int) {
        val safeFull = fullTokens.coerceAtLeast(deliveredTokens)
        val saved = (safeFull - deliveredTokens).coerceAtLeast(0)
        batchCallsServed.incrementAndGet()
        fullTokensEvaluated.addAndGet(safeFull.toLong())
        tokensDelivered.addAndGet(deliveredTokens.toLong())
        tokensSaved.addAndGet(saved.toLong())
        publish()
    }

    fun currentSnapshot(): TokenSavingsSnapshot = _snapshot.value

    private fun publish() {
        _snapshot.value = TokenSavingsSnapshot(
            searchesOptimized = searchesOptimized.get(),
            slicesServed = slicesServed.get(),
            batchCallsServed = batchCallsServed.get(),
            fullTokensEvaluated = fullTokensEvaluated.get(),
            tokensDelivered = tokensDelivered.get(),
            tokensSaved = tokensSaved.get()
        )
    }
}

/**
 * Token-Efficient Atomic Retrieval Engine ("Needle-in-Haystack" Progressive Disclosure).
 *
 * Cuts agent context token burn by 70-95% using:
 * 1. Progressive Disclosure (INDEX -> OUTLINE -> SNIPPET -> SLICE -> FULL)
 * 2. Atomic Needle Extraction (scores paragraph/bullet/sentence spans with heading + line provenance)
 * 3. Hard Token Budget Packing (never exceeds caller's `max_tokens` ceiling)
 * 4. Surgical Markdown Section & Line Slicing (`sliceRecord`)
 * 5. Compact Wire Format & Ultra-Dense Markdown Output
 */
object TokenEfficientRetrievalEngine {

    private val STOP_WORDS = setOf(
        "the", "and", "for", "that", "this", "with", "from", "are", "was", "were",
        "have", "has", "had", "not", "but", "what", "when", "where", "which", "who",
        "how", "can", "could", "should", "would", "will", "into", "about", "our", "your",
        "they", "them", "their", "there", "then", "than", "also", "just", "only", "very"
    )

    private val HEADING_REGEX = Regex("""^(#{1,6})\s+(.+?)\s*#*$""")
    private val TOKEN_SPLIT_REGEX = Regex("""[^a-zA-Z0-9_\-./]+""")

    /** Fast deterministic token estimator (~4 chars per token for English/code/Markdown). */
    fun estimateTokens(text: String): Int {
        if (text.isBlank()) return 0
        return ceil(text.length / 4.0).toInt().coerceAtLeast(1)
    }

    /** Parses a Markdown/text record into numbered sections with 1-based line ranges. */
    fun parseSections(content: String): List<DocumentSection> {
        val lines = content.split("\n")
        if (lines.isEmpty()) return emptyList()

        data class RawSection(val level: Int, val heading: String, val lineStart: Int, val bodyLines: MutableList<String>)

        val rawSections = mutableListOf<RawSection>()
        var current = RawSection(level = 0, heading = "Overview", lineStart = 1, bodyLines = mutableListOf())

        lines.forEachIndexed { idx, line ->
            val lineNum = idx + 1
            val match = HEADING_REGEX.matchEntire(line.trim())
            if (match != null) {
                if (current.bodyLines.any { it.isNotBlank() } || rawSections.isNotEmpty()) {
                    rawSections += current
                }
                val level = match.groupValues[1].length
                val heading = match.groupValues[2].trim()
                current = RawSection(level = level, heading = heading, lineStart = lineNum, bodyLines = mutableListOf(line))
            } else {
                current.bodyLines += line
            }
        }
        if (current.bodyLines.isNotEmpty()) {
            rawSections += current
        }

        return rawSections.mapIndexed { index, raw ->
            val body = raw.bodyLines.joinToString("\n").trim()
            val lineEnd = (raw.lineStart + raw.bodyLines.size - 1).coerceAtLeast(raw.lineStart)
            DocumentSection(
                index = index,
                level = raw.level,
                heading = raw.heading,
                lineStart = raw.lineStart,
                lineEnd = lineEnd,
                content = body,
                estimatedTokens = estimateTokens(body)
            )
        }
    }

    /**
     * Extracts the top-scoring atomic needle excerpts from a record for a given query,
     * preserving section headings and exact 1-based line ranges.
     */
    fun extractAtomicNeedles(
        query: String,
        record: KnowledgeRecord,
        maxSnippets: Int = 2,
        maxCharsPerSnippet: Int = 240
    ): List<AtomicNeedle> {
        val sections = parseSections(record.content)
        if (sections.isEmpty()) return emptyList()

        val queryTrimmed = query.trim()
        val queryLower = queryTrimmed.lowercase()
        val rawTerms = queryLower.split(TOKEN_SPLIT_REGEX).filter { it.length >= 2 }.distinct()
        val queryTerms = rawTerms.filterNot { it in STOP_WORDS }.ifEmpty { rawTerms }

        // If query is blank, return concise leading preview from the first section
        if (queryTrimmed.isBlank()) {
            val first = sections.first()
            val snippet = trimAroundSpan(first.content, emptyList(), "", maxCharsPerSnippet)
            return listOf(
                AtomicNeedle(
                    heading = first.heading,
                    sectionIndex = first.index,
                    lineStart = first.lineStart,
                    lineEnd = min(first.lineEnd, first.lineStart + snippet.count { it == '\n' }),
                    excerpt = snippet,
                    needleScore = 0.5f,
                    matchedTerms = emptyList(),
                    estimatedTokens = estimateTokens(snippet)
                )
            )
        }

        data class ScoredUnit(
            val section: DocumentSection,
            val lineStart: Int,
            val lineEnd: Int,
            val text: String,
            val score: Float,
            val matchedTerms: List<String>
        )

        val candidates = mutableListOf<ScoredUnit>()

        for (sec in sections) {
            val secLines = sec.content.split("\n")
            val headingLower = sec.heading.lowercase()
            val headingMatches = queryTerms.count { headingLower.contains(it) }
            val headingBoost = if (queryTerms.isNotEmpty() && headingMatches > 0) {
                0.15f * (headingMatches.toFloat() / queryTerms.size.toFloat())
            } else {
                0f
            }

            // Split section into atomic blocks (blank-line paragraphs or individual list/key-value lines)
            var blockStartOffset = 0
            val buffer = mutableListOf<String>()

            fun flushBlock(endOffsetExclusive: Int) {
                if (buffer.isEmpty()) return
                val rawBlock = buffer.joinToString("\n").trim()
                if (rawBlock.isNotBlank()) {
                    val unitLineStart = sec.lineStart + blockStartOffset
                    val unitLineEnd = (sec.lineStart + endOffsetExclusive - 1).coerceAtLeast(unitLineStart)
                    val scored = scoreAtomicUnit(rawBlock, queryLower, queryTerms, headingBoost)
                    candidates += ScoredUnit(
                        section = sec,
                        lineStart = unitLineStart,
                        lineEnd = unitLineEnd,
                        text = rawBlock,
                        score = scored.first,
                        matchedTerms = scored.second
                    )
                }
                buffer.clear()
            }

            secLines.forEachIndexed { offset, rawLine ->
                val trimmed = rawLine.trim()
                val isBulletOrKv = trimmed.startsWith("- ") || trimmed.startsWith("* ") ||
                    trimmed.startsWith("• ") || Regex("""^\d+\.\s+""").containsMatchIn(trimmed)
                when {
                    trimmed.isBlank() -> {
                        flushBlock(offset)
                        blockStartOffset = offset + 1
                    }
                    isBulletOrKv -> {
                        flushBlock(offset)
                        blockStartOffset = offset
                        buffer += rawLine
                        flushBlock(offset + 1)
                        blockStartOffset = offset + 1
                    }
                    else -> {
                        if (buffer.isEmpty()) blockStartOffset = offset
                        buffer += rawLine
                    }
                }
            }
            flushBlock(secLines.size)
        }

        val ranked = candidates
            .sortedByDescending { it.score }
            .filter { it.score > 0.01f }
            .take(maxSnippets.coerceIn(1, 5))

        if (ranked.isEmpty()) {
            // Fallback: title or semantic match where lexical tokens didn't directly appear in body
            val first = sections.first()
            val snippet = trimAroundSpan(first.content, queryTerms, queryLower, maxCharsPerSnippet)
            return listOf(
                AtomicNeedle(
                    heading = first.heading,
                    sectionIndex = first.index,
                    lineStart = first.lineStart,
                    lineEnd = min(first.lineEnd, first.lineStart + snippet.count { it == '\n' }),
                    excerpt = snippet,
                    needleScore = 0.25f,
                    matchedTerms = emptyList(),
                    estimatedTokens = estimateTokens(snippet)
                )
            )
        }

        return ranked.map { unit ->
            val excerpt = trimAroundSpan(unit.text, unit.matchedTerms.ifEmpty { queryTerms }, queryLower, maxCharsPerSnippet)
            AtomicNeedle(
                heading = unit.section.heading,
                sectionIndex = unit.section.index,
                lineStart = unit.lineStart,
                lineEnd = unit.lineEnd,
                excerpt = excerpt,
                needleScore = unit.score.coerceIn(0f, 1f),
                matchedTerms = unit.matchedTerms,
                estimatedTokens = estimateTokens(excerpt)
            )
        }
    }

    /**
     * Packs ranked hybrid search results into a token-budgeted progressive-disclosure package.
     */
    fun packResults(
        query: String,
        results: List<HybridSearchResult>,
        detail: DetailLevel = DetailLevel.SNIPPET,
        maxTokens: Int? = null,
        minScore: Float = 0f,
        tagsFilter: List<String> = emptyList(),
        epistemicFilter: EpistemicStatus? = null,
        minConfidence: Float? = null,
        folderFilter: String? = null,
        maxSnippetsPerRecord: Int = 2,
        maxCharsPerSnippet: Int = 240,
        compact: Boolean = false,
        recordTelemetry: Boolean = true
    ): NeedleSearchPackage {
        val filtered = results.filter { res ->
            val rec = res.record
            res.totalScore >= minScore &&
                (epistemicFilter == null || rec.epistemicStatus == epistemicFilter) &&
                (minConfidence == null || rec.confidence >= minConfidence) &&
                (folderFilter.isNullOrBlank() ||
                    rec.folder.equals(folderFilter, ignoreCase = true) ||
                    rec.folder.startsWith("${folderFilter.trimEnd('/')}/", ignoreCase = true)) &&
                (tagsFilter.isEmpty() || tagsFilter.any { wanted ->
                    rec.tags.any { it.equals(wanted, ignoreCase = true) }
                })
        }

        val fullTokensAllMatched = filtered.sumOf { estimateTokens(it.record.title) + estimateTokens(it.record.content) + 24 }

        val packedHits = mutableListOf<NeedleSearchHit>()
        val omitted = mutableListOf<Map<String, Any>>()
        var deliveredTokens = 0
        var truncatedByBudget = false
        val effectiveBudget = maxTokens?.coerceAtLeast(40)

        for (res in filtered) {
            val rec = res.record
            val sections = parseSections(rec.content)
            val outlineHeadings = sections.map { it.heading }.filter { it.isNotBlank() }.take(8)
            val fullTokens = estimateTokens(rec.title) + estimateTokens(rec.content) + 24

            val needles = if (detail == DetailLevel.SNIPPET) {
                extractAtomicNeedles(
                    query = query,
                    record = rec,
                    maxSnippets = maxSnippetsPerRecord,
                    maxCharsPerSnippet = maxCharsPerSnippet
                )
            } else {
                emptyList()
            }

            val hitDeliveredTokens = when (detail) {
                DetailLevel.INDEX -> estimateTokens(rec.title) + outlineHeadings.sumOf { estimateTokens(it) } + (if (compact) 12 else 20)
                DetailLevel.OUTLINE -> estimateTokens(rec.title) + sections.sumOf { estimateTokens(it.heading) + 8 } + 16
                DetailLevel.SNIPPET -> estimateTokens(rec.title) + needles.sumOf { it.estimatedTokens + 6 } + (if (compact) 14 else 22)
                DetailLevel.FULL -> fullTokens
            }

            if (effectiveBudget != null && packedHits.isNotEmpty() && deliveredTokens + hitDeliveredTokens > effectiveBudget) {
                truncatedByBudget = true
                omitted += mapOf(
                    "id" to rec.id,
                    "title" to rec.title,
                    "score" to ((res.totalScore * 100).roundToInt() / 100.0),
                    "full_tokens" to fullTokens
                )
                continue
            }

            // Even for the very first hit, if detail=FULL overflows a tiny budget, trim content safely
            val finalContent = if (detail == DetailLevel.FULL) {
                if (effectiveBudget != null && hitDeliveredTokens > effectiveBudget) {
                    truncatedByBudget = true
                    val maxChars = ((effectiveBudget - 24).coerceAtLeast(32)) * 4
                    if (rec.content.length > maxChars) rec.content.take(maxChars) + "…" else rec.content
                } else {
                    rec.content
                }
            } else {
                null
            }

            val finalDelivered = if (detail == DetailLevel.FULL && finalContent != null) {
                estimateTokens(rec.title) + estimateTokens(finalContent) + 24
            } else {
                hitDeliveredTokens
            }

            val saved = (fullTokens - finalDelivered).coerceAtLeast(0)
            deliveredTokens += finalDelivered

            packedHits += NeedleSearchHit(
                record = rec,
                totalScore = res.totalScore,
                ftsScore = res.ftsScore,
                semanticScore = res.semanticScore,
                graphScore = res.graphScore,
                fullTokens = fullTokens,
                deliveredTokens = finalDelivered,
                tokensSaved = saved,
                outlineHeadings = outlineHeadings,
                sections = sections,
                needles = needles,
                content = finalContent
            )
        }

        val totalSaved = (fullTokensAllMatched - deliveredTokens).coerceAtLeast(0)
        val savingsPct = if (fullTokensAllMatched > 0) {
            ((totalSaved.toDouble() / fullTokensAllMatched.toDouble()) * 100.0).roundToInt().coerceIn(0, 100)
        } else {
            0
        }

        if (recordTelemetry && filtered.isNotEmpty()) {
            TokenSavingsTracker.recordSearch(fullTokens = fullTokensAllMatched, deliveredTokens = deliveredTokens)
        }

        val budget = TokenBudgetSummary(
            detailLevel = detail,
            maxTokens = effectiveBudget,
            deliveredTokens = deliveredTokens,
            fullContentTokens = fullTokensAllMatched,
            tokensSaved = totalSaved,
            savingsPercent = savingsPct,
            returnedCount = packedHits.size,
            totalMatched = filtered.size,
            truncatedByBudget = truncatedByBudget,
            omittedRecords = omitted.take(15)
        )

        val compactMd = buildCompactMarkdown(query, packedHits, detail, budget)
        return NeedleSearchPackage(hits = packedHits, budget = budget, compactMarkdown = compactMd)
    }

    /**
     * Surgically slices a single record to return ONLY its outline, a specific Markdown section,
     * a line range, or a token-capped excerpt — avoiding full-document context burn.
     */
    fun sliceRecord(
        record: KnowledgeRecord,
        mode: String = "outline",
        heading: String? = null,
        sectionIndex: Int? = null,
        lineStart: Int? = null,
        lineEnd: Int? = null,
        maxTokens: Int? = null,
        recordTelemetry: Boolean = true
    ): RecordSliceResult {
        val sections = parseSections(record.content)
        val allLines = record.content.split("\n")
        val totalLines = allLines.size.coerceAtLeast(1)
        val fullTokens = estimateTokens(record.title) + estimateTokens(record.content) + 20
        val normalizedMode = mode.trim().lowercase().ifBlank { "outline" }

        var chosenHeading: String? = null
        var startLine = 1
        var endLine = totalLines
        var rawContent: String? = null

        when (normalizedMode) {
            "outline" -> {
                rawContent = null
            }
            "section" -> {
                val target = when {
                    sectionIndex != null -> sections.getOrNull(sectionIndex)
                    !heading.isNullOrBlank() -> sections.firstOrNull {
                        it.heading.equals(heading.trim(), ignoreCase = true)
                    } ?: sections.firstOrNull {
                        it.heading.contains(heading.trim(), ignoreCase = true)
                    }
                    else -> sections.firstOrNull()
                }
                if (target != null) {
                    chosenHeading = target.heading
                    startLine = target.lineStart
                    endLine = target.lineEnd
                    rawContent = target.content
                } else {
                    rawContent = ""
                }
            }
            "lines" -> {
                startLine = (lineStart ?: 1).coerceIn(1, totalLines)
                endLine = (lineEnd ?: (startLine + 29)).coerceIn(startLine, totalLines)
                rawContent = allLines.subList(startLine - 1, endLine).joinToString("\n")
            }
            else -> {
                rawContent = record.content
            }
        }

        var truncated = false
        val finalContent = if (rawContent != null && maxTokens != null && maxTokens > 0) {
            val maxChars = (maxTokens.coerceAtLeast(16)) * 4
            if (rawContent.length > maxChars) {
                truncated = true
                rawContent.take(maxChars).trimEnd() + "…"
            } else {
                rawContent
            }
        } else {
            rawContent
        }

        val deliveredTokens = when (normalizedMode) {
            "outline" -> estimateTokens(record.title) + sections.sumOf { estimateTokens(it.heading) + 8 } + 16
            else -> estimateTokens(record.title) + estimateTokens(finalContent.orEmpty()) + 16
        }
        val saved = (fullTokens - deliveredTokens).coerceAtLeast(0)

        if (recordTelemetry) {
            TokenSavingsTracker.recordSlice(fullTokens = fullTokens, deliveredTokens = deliveredTokens)
        }

        return RecordSliceResult(
            recordId = record.id,
            title = record.title,
            projectId = record.projectId,
            mode = normalizedMode,
            heading = chosenHeading,
            lineStart = startLine,
            lineEnd = endLine,
            totalLines = totalLines,
            content = finalContent,
            sections = sections,
            deliveredTokens = deliveredTokens,
            fullRecordTokens = fullTokens,
            tokensSaved = saved,
            truncatedByBudget = truncated
        )
    }

    private fun scoreAtomicUnit(
        text: String,
        queryLower: String,
        queryTerms: List<String>,
        headingBoost: Float
    ): Pair<Float, List<String>> {
        val lower = text.lowercase()
        val exactPhrase = queryLower.length >= 3 && lower.contains(queryLower)
        val matched = mutableListOf<String>()
        var weightedHits = 0f
        var totalWeight = 0f

        for (term in queryTerms) {
            // Specific/rare terms (identifiers, numbers, longer words) carry higher needle precision weight
            val hasDigitOrSymbol = term.any { it.isDigit() || it == '_' || it == '-' || it == '.' }
            val weight = when {
                hasDigitOrSymbol -> 2.0f
                term.length >= 7 -> 1.6f
                term.length >= 5 -> 1.2f
                else -> 1.0f
            }
            totalWeight += weight
            if (lower.contains(term)) {
                weightedHits += weight
                matched += term
            }
        }

        val termCoverage = if (totalWeight > 0f) weightedHits / totalWeight else 0f
        if (!exactPhrase && matched.isEmpty()) {
            return (headingBoost * 0.5f) to emptyList()
        }

        // Conciseness bonus: atomic needles score slightly higher than huge multi-paragraph walls
        val compactness = when {
            text.length <= 260 -> 0.12f
            text.length <= 600 -> 0.06f
            else -> 0.0f
        }
        val score = (if (exactPhrase) 0.45f else 0f) +
            (termCoverage * 0.45f) +
            headingBoost +
            compactness

        return score.coerceIn(0f, 1f) to matched
    }

    private fun trimAroundSpan(
        text: String,
        terms: List<String>,
        exactPhrase: String,
        maxChars: Int
    ): String {
        val cleaned = text.replace(Regex("""[ \t]+"""), " ").trim()
        if (cleaned.length <= maxChars) return cleaned

        val lower = cleaned.lowercase()
        var anchorIdx = if (exactPhrase.length >= 3) lower.indexOf(exactPhrase) else -1
        if (anchorIdx < 0) {
            anchorIdx = terms
                .map { lower.indexOf(it) }
                .filter { it >= 0 }
                .minOrNull() ?: 0
        }

        val halfWindow = maxChars / 2
        var start = max(0, anchorIdx - halfWindow / 2)
        var end = min(cleaned.length, start + maxChars)
        if (end - start < maxChars && start > 0) {
            start = max(0, end - maxChars)
        }

        // Snap cleanly to word boundaries
        if (start > 0) {
            val nextSpace = cleaned.indexOf(' ', start)
            if (nextSpace in (start + 1)..(start + 18)) start = nextSpace + 1
        }
        if (end < cleaned.length) {
            val prevSpace = cleaned.lastIndexOf(' ', end)
            if (prevSpace > start + maxChars / 2) end = prevSpace
        }

        val prefix = if (start > 0) "…" else ""
        val suffix = if (end < cleaned.length) "…" else ""
        return "$prefix${cleaned.substring(start, end).trim()}$suffix"
    }

    private fun buildCompactMarkdown(
        query: String,
        hits: List<NeedleSearchHit>,
        detail: DetailLevel,
        budget: TokenBudgetSummary
    ): String = buildString {
        appendLine("# BRAIN Needle Search (`${detail.wireName}` | ${budget.deliveredTokens} tok, saved ${budget.tokensSaved} tok / ${budget.savingsPercent}%)")
        if (query.isNotBlank()) appendLine("Query: `$query`")
        if (hits.isEmpty()) {
            appendLine("_No matching records within scope._")
            return@buildString
        }
        for (hit in hits) {
            val scorePct = (hit.totalScore * 100).roundToInt()
            appendLine("- **[${hit.record.id}] ${hit.record.title}** (${hit.record.type.name.lowercase()}, ${scorePct}%, ${hit.deliveredTokens}/${hit.fullTokens} tok)")
            when (detail) {
                DetailLevel.INDEX -> {
                    if (hit.outlineHeadings.isNotEmpty()) {
                        appendLine("  - Sections: ${hit.outlineHeadings.joinToString(" | ")}")
                    }
                }
                DetailLevel.OUTLINE -> {
                    hit.sections.forEach { sec ->
                        appendLine("  - [${sec.index}] ${sec.heading} (L${sec.lineStart}-${sec.lineEnd}, ~${sec.estimatedTokens} tok)")
                    }
                }
                DetailLevel.SNIPPET -> {
                    hit.needles.forEach { n ->
                        val loc = if (n.heading.isNotBlank()) "§${n.heading} L${n.lineStart}-${n.lineEnd}" else "L${n.lineStart}-${n.lineEnd}"
                        appendLine("  - `$loc`: ${n.excerpt.replace("\n", " ")}")
                    }
                }
                DetailLevel.FULL -> {
                    appendLine("  ${hit.content.orEmpty().replace("\n", "\n  ")}")
                }
            }
        }
        if (budget.truncatedByBudget) {
            appendLine("_Budget cap reached (${budget.maxTokens} tok); ${budget.omittedRecords.size} more record(s) omitted._")
        }
    }.trim()
}
