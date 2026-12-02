package com.example.brain.intelligence

import com.example.brain.core.model.EntityRelationship
import com.example.brain.core.model.HybridSearchResult
import com.example.brain.core.model.KnowledgeRecord
import com.example.brain.core.model.KnowledgeType
import com.example.brain.core.model.ScopeRestriction
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.min

/**
 * Lightweight in-memory salience tracker recording recall frequency and recency (P2-2).
 * Frequently recalled memories get a gentle bounded salience lift without needing a DB migration.
 */
object MemorySalienceTracker {
    private data class SalienceEntry(
        val count: AtomicInteger = AtomicInteger(0),
        val lastRecalledAt: AtomicLong = AtomicLong(0L)
    )

    private val entries = ConcurrentHashMap<String, SalienceEntry>()

    fun recordRecall(recordId: String, now: Long = System.currentTimeMillis()) {
        val entry = entries.computeIfAbsent(recordId) { SalienceEntry() }
        entry.count.incrementAndGet()
        entry.lastRecalledAt.set(now)
    }

    fun recallCount(recordId: String): Int = entries[recordId]?.count?.get() ?: 0

    fun salienceBoost(recordId: String, now: Long = System.currentTimeMillis()): Float {
        val entry = entries[recordId] ?: return 0f
        val count = entry.count.get()
        if (count <= 0) return 0f
        val daysSince = ((now - entry.lastRecalledAt.get()).coerceAtLeast(0L)) / (1000.0 * 60.0 * 60.0 * 24.0)
        val decay = exp(-daysSince / 14.0).toFloat()
        val freq = (ln(1.0 + count.toDouble()) / ln(12.0)).toFloat().coerceIn(0f, 1f)
        return (0.04f * freq * decay).coerceIn(0f, 0.04f)
    }
}

/**
 * Calibrated Hybrid Retrieval Engine combining:
 * 1. Word-boundary BM25 + stem + typo-tolerant lexical scoring
 * 2. 256-dim stop-word-filtered semantic vector cosine similarity with noise-floor calibration
 * 3. Reciprocal Rank Fusion (RRF) blending lexical + semantic rankings cleanly
 * 4. Relationship graph proximity + automatic demotion for superseded records (P2-2)
 * 5. Zero-work fast path for blank/whitespace/gibberish queries (eliminates false-positive token burn)
 */
class HybridRetrievalEngine(
    private val embeddingProvider: EmbeddingProvider
) {
    companion object {
        const val DEFAULT_MIN_SCORE = 0.22f
        private const val SEMANTIC_NOISE_FLOOR = 0.16f
        private const val PURE_SEMANTIC_GATE = 0.26f
        private const val SUPERSEDED_PENALTY = 0.55f
        private val TOKEN_SPLIT_REGEX = Regex("[^a-z0-9_-]+")
    }

    fun rank(
        query: String,
        allRecords: List<KnowledgeRecord>,
        ftsMatchedIds: Set<String>,
        relationships: List<EntityRelationship>,
        scope: ScopeRestriction? = null,
        filterProjectId: String? = null,
        filterType: KnowledgeType? = null,
        semanticEnabled: Boolean = true,
        limit: Int = 25,
        now: Long = System.currentTimeMillis(),
        minScore: Float = DEFAULT_MIN_SCORE
    ): List<HybridSearchResult> {
        val queryTrimmed = query.trim()
        // P0-4: Empty or whitespace queries immediately return [] with zero DB/embedding work
        if (queryTrimmed.isEmpty()) return emptyList()

        val queryLower = queryTrimmed.lowercase()
        val rawTokens = queryLower.split(TOKEN_SPLIT_REGEX).filter { it.length >= 2 }.distinct()
        val queryTokens = rawTokens.filterNot { it in LocalNgramEmbeddingProvider.STOP_WORDS }
        // Pure punctuation / SQL noise / stop-word-only queries return []
        if (queryTokens.isEmpty()) return emptyList()

        val candidates = allRecords.filter { rec ->
            (scope == null || scope.permitsRecord(rec)) &&
                (filterProjectId.isNullOrBlank() || rec.projectId == filterProjectId) &&
                (filterType == null || rec.type == filterType)
        }
        if (candidates.isEmpty()) return emptyList()

        val queryStems = queryTokens.map { LocalNgramEmbeddingProvider.lightStem(it) }
        val queryVec = if (semanticEnabled) embeddingProvider.embed(queryTrimmed) else emptyList()

        // Pre-tokenize candidate corpus once for BM25-style IDF weighting
        val docTokenSets = candidates.associate { rec ->
            val titleTokens = tokenize(rec.title)
            val tagTokens = tokenize(rec.tags.joinToString(" ") + " " + rec.category)
            val bodyTokens = tokenize(rec.content)
            rec.id to Triple(titleTokens, tagTokens, bodyTokens)
        }
        val corpusSize = candidates.size.coerceAtLeast(1)
        val dfByQueryIdx = IntArray(queryTokens.size) { qIdx ->
            val qTok = queryTokens[qIdx]
            val qStem = queryStems[qIdx]
            candidates.count { rec ->
                val (tSet, tagSet, bSet) = docTokenSets[rec.id]!!
                hasTokenMatch(qTok, qStem, tSet) || hasTokenMatch(qTok, qStem, tagSet) || hasTokenMatch(qTok, qStem, bSet)
            }
        }

        // Identify superseded record IDs (target of any "supersedes" edge) for P2-2 demotion
        val supersededIds = relationships
            .filter { it.relationType.equals("supersedes", ignoreCase = true) }
            .map { it.targetId }
            .toSet()

        data class PreliminaryScore(
            val record: KnowledgeRecord,
            val lexicalScore: Float,
            val calibratedSemantic: Float,
            val hasLexicalSignal: Boolean
        )

        val directSeeds = mutableSetOf<String>()
        val scored = candidates.map { rec ->
            val (titleTokens, tagTokens, bodyTokens) = docTokenSets[rec.id]!!
            val ftsHit = rec.id in ftsMatchedIds
            val bm25 = computeBm25LexicalScore(
                queryLower = queryLower,
                queryTokens = queryTokens,
                queryStems = queryStems,
                dfByQueryIdx = dfByQueryIdx,
                corpusSize = corpusSize,
                record = rec,
                titleTokens = titleTokens,
                tagTokens = tagTokens,
                bodyTokens = bodyTokens
            )
            // Combine FTS hit with word-boundary BM25 (FTS alone without meaningful term match is capped)
            val lexicalScore = when {
                bm25 > 0f && ftsHit -> (0.20f + 0.80f * bm25).coerceAtMost(1f)
                bm25 > 0f -> bm25.coerceAtMost(0.95f)
                ftsHit && queryTokens.any { rec.title.lowercase().contains(it) || rec.content.lowercase().contains(it) } -> 0.45f
                else -> 0f
            }

            val rawSemantic = if (semanticEnabled && queryVec.isNotEmpty()) {
                val recVec = if (rec.embedding.size == queryVec.size) {
                    rec.embedding
                } else {
                    embeddingProvider.embed("${rec.title} ${rec.tags.joinToString(" ")} ${rec.content}")
                }
                LocalNgramEmbeddingProvider.cosineSimilarity(queryVec, recVec)
            } else {
                0f
            }

            // Subtract baseline noise floor and rescale so unrelated text drops to 0.0
            val calibratedSemantic = if (rawSemantic <= SEMANTIC_NOISE_FLOOR) {
                0f
            } else {
                ((rawSemantic - SEMANTIC_NOISE_FLOOR) / (1f - SEMANTIC_NOISE_FLOOR)).coerceIn(0f, 1f)
            }

            val hasLexical = lexicalScore >= 0.14f
            if (lexicalScore >= 0.45f || calibratedSemantic >= 0.35f) {
                directSeeds += rec.id
            }
            PreliminaryScore(rec, lexicalScore, calibratedSemantic, hasLexical)
        }

        // Reciprocal Rank Fusion (RRF) ranks for lexical & semantic signals
        val lexRanks = scored.filter { it.lexicalScore > 0f }
            .sortedByDescending { it.lexicalScore }
            .mapIndexed { idx, s -> s.record.id to (idx + 1) }
            .toMap()
        val semRanks = scored.filter { it.calibratedSemantic > 0f }
            .sortedByDescending { it.calibratedSemantic }
            .mapIndexed { idx, s -> s.record.id to (idx + 1) }
            .toMap()

        // Adjacency index for 1-hop relationship traversal
        val adjacency = mutableMapOf<String, MutableList<EntityRelationship>>()
        for (rel in relationships) {
            adjacency.getOrPut(rel.sourceId) { mutableListOf() }.add(rel)
            adjacency.getOrPut(rel.targetId) { mutableListOf() }.add(rel)
        }

        val effectiveCutoff = minScore.coerceAtLeast(0f)

        return scored.mapNotNull { item ->
            val rec = item.record
            val rels = adjacency[rec.id].orEmpty()
            val connectedSeedRels = rels.count {
                (it.sourceId in directSeeds && it.sourceId != rec.id) ||
                    (it.targetId in directSeeds && it.targetId != rec.id)
            }
            val graphScore = (connectedSeedRels * 0.35f).coerceAtMost(1f)

            // Strict false-positive rejection gate:
            // Must have meaningful lexical/stem/typo overlap OR genuinely strong calibrated semantic match
            // OR direct graph connection to a high-confidence seed with non-trivial semantic signal
            val passesGate = item.hasLexicalSignal ||
                item.calibratedSemantic >= PURE_SEMANTIC_GATE ||
                (graphScore > 0f && item.calibratedSemantic >= 0.12f)
            if (!passesGate) return@mapNotNull null

            val rrfK = 10f
            val rrfLex = lexRanks[rec.id]?.let { 1f / (rrfK + it) } ?: 0f
            val rrfSem = semRanks[rec.id]?.let { 1f / (rrfK + it) } ?: 0f
            val rrfNormalized = ((rrfLex + rrfSem) / (2f / (rrfK + 1f))).coerceIn(0f, 1f)

            val ageDays = ((now - rec.updatedAt).coerceAtLeast(0L)) / (1000.0 * 60.0 * 60.0 * 24.0)
            val recencyScore = exp(-ageDays / 30.0).toFloat().coerceIn(0.05f, 1f)
            val salienceBoost = MemorySalienceTracker.salienceBoost(rec.id, now)

            var total = (0.50f * item.lexicalScore) +
                (0.28f * item.calibratedSemantic) +
                (0.10f * rrfNormalized) +
                (0.06f * graphScore) +
                (0.04f * recencyScore) +
                (0.02f * rec.confidence) +
                salienceBoost

            // P2-2: Demote stale records that have been explicitly superseded by newer facts
            if (rec.id in supersededIds) {
                total *= SUPERSEDED_PENALTY
            }

            val clamped = total.coerceIn(0f, 1f)
            if (clamped < effectiveCutoff) return@mapNotNull null

            HybridSearchResult(
                record = rec,
                totalScore = clamped,
                ftsScore = item.lexicalScore,
                semanticScore = item.calibratedSemantic,
                graphScore = graphScore,
                recencyScore = recencyScore,
                matchedRelations = rels.size
            )
        }
            .sortedByDescending { it.totalScore }
            .take(limit.coerceAtLeast(1))
    }

    private fun tokenize(text: String): Set<String> {
        if (text.isBlank()) return emptySet()
        return text.lowercase()
            .split(TOKEN_SPLIT_REGEX)
            .filter { it.length >= 2 }
            .toSet()
    }

    private fun computeBm25LexicalScore(
        queryLower: String,
        queryTokens: List<String>,
        queryStems: List<String>,
        dfByQueryIdx: IntArray,
        corpusSize: Int,
        record: KnowledgeRecord,
        titleTokens: Set<String>,
        tagTokens: Set<String>,
        bodyTokens: Set<String>
    ): Float {
        val fullHaystack = "${record.title} ${record.content} ${record.tags.joinToString(" ")}".lowercase()
        val exactPhrase = queryLower.length >= 4 && fullHaystack.contains(queryLower)

        var matchedWeight = 0f
        var totalWeight = 0f

        for (i in queryTokens.indices) {
            val qTok = queryTokens[i]
            val qStem = queryStems[i]
            val df = dfByQueryIdx[i]
            val idf = ln(1.0 + ((corpusSize - df + 0.5) / (df + 0.5)).coerceAtLeast(0.1)).toFloat().coerceIn(0.4f, 3.0f)
            val rarityBoost = if (qTok.any { it.isDigit() || it == '-' || it == '_' }) 1.6f else 1.0f
            val termWeight = idf * rarityBoost
            totalWeight += termWeight

            val bestMatch = maxOf(
                tokenMatchStrength(qTok, qStem, titleTokens) * 1.15f,
                tokenMatchStrength(qTok, qStem, tagTokens) * 1.05f,
                tokenMatchStrength(qTok, qStem, bodyTokens)
            ).coerceAtMost(1.0f)

            matchedWeight += termWeight * bestMatch
        }

        val coverage = if (totalWeight > 0f) (matchedWeight / totalWeight).coerceIn(0f, 1f) else 0f
        if (coverage <= 0f && !exactPhrase) return 0f

        return (if (exactPhrase) 0.35f + 0.65f * coverage else coverage * 0.90f).coerceIn(0f, 1f)
    }

    private fun hasTokenMatch(qTok: String, qStem: String, docTokens: Set<String>): Boolean =
        tokenMatchStrength(qTok, qStem, docTokens) > 0f

    private fun tokenMatchStrength(qTok: String, qStem: String, docTokens: Set<String>): Float {
        if (docTokens.isEmpty()) return 0f
        if (qTok in docTokens) return 1.0f
        // Stem or prefix match (only for meaningful length >= 4)
        for (dt in docTokens) {
            if (qStem.length >= 4 && LocalNgramEmbeddingProvider.lightStem(dt) == qStem) return 0.90f
            if (qTok.length >= 4 && dt.length >= 4 && (dt.startsWith(qTok) || qTok.startsWith(dt))) return 0.80f
        }
        // Single-character typo tolerance (edit distance <= 1 for words >= 5 chars)
        if (qTok.length >= 5) {
            for (dt in docTokens) {
                if (dt.length >= 5 && abs(dt.length - qTok.length) <= 1 && isWithinEditDistance1(qTok, dt)) {
                    return 0.72f
                }
            }
        }
        return 0f
    }

    private fun isWithinEditDistance1(a: String, b: String): Boolean {
        val lenDiff = abs(a.length - b.length)
        if (lenDiff > 1) return false
        var i = 0
        var j = 0
        var edits = 0
        while (i < a.length && j < b.length) {
            if (a[i] == b[j]) {
                i++
                j++
            } else {
                edits++
                if (edits > 1) return false
                when {
                    a.length > b.length -> i++
                    b.length > a.length -> j++
                    else -> {
                        // Also allow adjacent transposition (e.g., "teh" vs "the" or "clikchouse")
                        if (i + 1 < a.length && j + 1 < b.length && a[i] == b[j + 1] && a[i + 1] == b[j]) {
                            i += 2
                            j += 2
                        } else {
                            i++
                            j++
                        }
                    }
                }
            }
        }
        if (i < a.length || j < b.length) edits++
        return edits <= 1
    }
}
