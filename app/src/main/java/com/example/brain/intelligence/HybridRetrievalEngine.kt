package com.example.brain.intelligence

import com.example.brain.core.model.EntityRelationship
import com.example.brain.core.model.HybridSearchResult
import com.example.brain.core.model.KnowledgeRecord
import com.example.brain.core.model.KnowledgeType
import com.example.brain.core.model.ScopeRestriction
import kotlin.math.exp

/**
 * Hybrid retrieval engine combining:
 * 1. SQLite FTS4 lexical match
 * 2. Local semantic vector cosine similarity
 * 3. Relationship graph traversal proximity
 * 4. Metadata & scope filtering
 * 5. Recency decay & epistemic confidence weighting
 */
class HybridRetrievalEngine(
    private val embeddingProvider: EmbeddingProvider
) {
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
        now: Long = System.currentTimeMillis()
    ): List<HybridSearchResult> {
        val queryTrimmed = query.trim()
        val queryLower = queryTrimmed.lowercase()
        val queryTokens = queryLower.split(Regex("\\s+")).filter { it.length >= 2 }
        val queryVec = if (semanticEnabled && queryTrimmed.isNotEmpty()) {
            embeddingProvider.embed(queryTrimmed)
        } else {
            emptyList()
        }

        val candidates = allRecords.filter { rec ->
            (scope == null || scope.permitsRecord(rec)) &&
                (filterProjectId.isNullOrBlank() || rec.projectId == filterProjectId) &&
                (filterType == null || rec.type == filterType)
        }

        // First pass: direct lexical + semantic matches to identify graph seed nodes
        val directSeeds = mutableSetOf<String>()
        val scoredPreliminary = candidates.map { rec ->
            val ftsHit = rec.id in ftsMatchedIds
            val lexicalBoost = computeLexicalOverlap(queryLower, queryTokens, rec)
            val ftsScore = when {
                ftsHit -> (0.75f + 0.25f * lexicalBoost).coerceAtMost(1f)
                lexicalBoost > 0f -> (lexicalBoost * 0.7f).coerceAtMost(0.7f)
                else -> 0f
            }
            val semanticScore = if (semanticEnabled && queryVec.isNotEmpty()) {
                val recVec = rec.embedding.ifEmpty { embeddingProvider.embed("${rec.title} ${rec.content}") }
                LocalNgramEmbeddingProvider.cosineSimilarity(queryVec, recVec)
            } else {
                0f
            }
            if (ftsScore >= 0.45f || semanticScore >= 0.35f) {
                directSeeds += rec.id
            }
            Triple(rec, ftsScore, semanticScore)
        }

        // Adjacency index for 1-hop relationship traversal
        val adjacency = mutableMapOf<String, MutableList<EntityRelationship>>()
        for (rel in relationships) {
            adjacency.getOrPut(rel.sourceId) { mutableListOf() }.add(rel)
            adjacency.getOrPut(rel.targetId) { mutableListOf() }.add(rel)
        }

        return scoredPreliminary.mapNotNull { (rec, ftsScore, semanticScore) ->
            val rels = adjacency[rec.id].orEmpty()
            val connectedSeedRels = rels.count { it.sourceId in directSeeds || it.targetId in directSeeds }
            val graphScore = (connectedSeedRels * 0.35f).coerceAtMost(1f)

            val ageDays = ((now - rec.updatedAt).coerceAtLeast(0L)) / (1000.0 * 60.0 * 60.0 * 24.0)
            val recencyScore = exp(-ageDays / 30.0).toFloat().coerceIn(0.05f, 1f)

            val total = if (queryTrimmed.isEmpty()) {
                (0.6f * recencyScore + 0.4f * rec.confidence)
            } else {
                val relevance = (0.45f * ftsScore) +
                    (0.35f * semanticScore) +
                    (0.10f * graphScore) +
                    (0.06f * recencyScore) +
                    (0.04f * rec.confidence)
                if (ftsScore <= 0f && semanticScore < 0.14f && graphScore <= 0f) {
                    return@mapNotNull null
                }
                relevance
            }

            HybridSearchResult(
                record = rec,
                totalScore = total.coerceIn(0f, 1f),
                ftsScore = ftsScore,
                semanticScore = semanticScore,
                graphScore = graphScore,
                recencyScore = recencyScore,
                matchedRelations = rels.size
            )
        }
            .sortedByDescending { it.totalScore }
            .take(limit.coerceAtLeast(1))
    }

    private fun computeLexicalOverlap(
        queryLower: String,
        queryTokens: List<String>,
        record: KnowledgeRecord
    ): Float {
        if (queryLower.isBlank()) return 0f
        val haystack = "${record.title} ${record.content} ${record.tags.joinToString(" ")} ${record.category}".lowercase()
        if (haystack.contains(queryLower)) return 1.0f
        if (queryTokens.isEmpty()) return 0f
        val hits = queryTokens.count { haystack.contains(it) }
        return hits.toFloat() / queryTokens.size.toFloat()
    }
}
