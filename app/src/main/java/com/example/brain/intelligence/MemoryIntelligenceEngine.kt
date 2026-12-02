package com.example.brain.intelligence

import com.example.brain.core.model.ConflictRecord
import com.example.brain.core.model.ConflictStatus
import com.example.brain.core.model.DuplicateCandidate
import com.example.brain.core.model.EpistemicStatus
import com.example.brain.core.model.ExtractedMemoryCandidate
import com.example.brain.core.model.KnowledgeRecord
import com.example.brain.core.model.KnowledgeType
import java.util.UUID

/**
 * Local, deterministic knowledge intelligence layer operating without any mandatory cloud LLM:
 * - Entity, tag, and [[WikiLink]] graph target extraction
 * - Proactive duplicate candidate detection
 * - Structured atomic memory/decision/task extraction from documents
 * - Contradiction / conflict detection (never silently overwrites conflicting facts)
 * - Consolidation summary generation
 */
class MemoryIntelligenceEngine(
    private val embeddingProvider: EmbeddingProvider
) {
    private val negationMarkers = setOf(
        "not", "never", "no", "disabled", "deprecated", "false", "avoid", "forbidden", "removed", "cannot", "won't"
    )

    fun extractTagsAndEntities(title: String, content: String): List<String> {
        val extracted = linkedSetOf<String>()
        // Extract explicit #tags
        Regex("#([a-zA-Z0-9_-]{2,32})").findAll("$title $content").forEach {
            extracted += it.groupValues[1].lowercase()
        }
        // Extract [[WikiLink]] entities
        extractWikiLinkTargets(content).forEach { target ->
            extracted += target.lowercase().replace(' ', '-')
        }
        return extracted.toList()
    }

    /**
     * Extracts raw [[WikiLink]] target titles so the storage layer can automatically create
     * directed 'mentions' relationships in the entity graph.
     */
    fun extractWikiLinkTargets(content: String): List<String> {
        return Regex("\\[\\[([^\\]|]{2,64})(?:\\|[^\\]]+)?]]")
            .findAll(content)
            .map { it.groupValues[1].trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .toList()
    }

    fun findDuplicate(
        candidateTitle: String,
        candidateContent: String,
        existing: List<KnowledgeRecord>,
        threshold: Float = 0.92f
    ): KnowledgeRecord? {
        val candidateVec = embeddingProvider.embed("$candidateTitle $candidateContent")
        return existing.firstOrNull { record ->
            val vec = record.embedding.ifEmpty { embeddingProvider.embed("${record.title} ${record.content}") }
            LocalNgramEmbeddingProvider.cosineSimilarity(candidateVec, vec) >= threshold
        }
    }

    /**
     * Scans the vault for near-duplicate pairs within the same project so operators can merge
     * redundant notes while preserving tags, version history, and graph relationships.
     */
    fun findDuplicatePairs(
        records: List<KnowledgeRecord>,
        threshold: Float = 0.84f
    ): List<DuplicateCandidate> {
        val sorted = records.sortedBy { it.createdAt }
        val vectors = sorted.associate { rec ->
            rec.id to rec.embedding.ifEmpty { embeddingProvider.embed("${rec.title} ${rec.content}") }
        }
        val pairs = mutableListOf<DuplicateCandidate>()
        val seenDuplicateIds = mutableSetOf<String>()

        for (i in sorted.indices) {
            val primary = sorted[i]
            if (primary.id in seenDuplicateIds) continue
            val primaryVec = vectors[primary.id] ?: continue
            val primaryTitleTokens = tokenize(primary.title)

            for (j in (i + 1) until sorted.size) {
                val other = sorted[j]
                if (other.projectId != primary.projectId || other.id in seenDuplicateIds) continue
                val otherVec = vectors[other.id] ?: continue
                val sim = LocalNgramEmbeddingProvider.cosineSimilarity(primaryVec, otherVec)
                val titleOverlap = jaccard(primaryTitleTokens, tokenize(other.title))
                val samePolarity = hasNegation(primary.content) == hasNegation(other.content)

                if (samePolarity && (sim >= threshold || (titleOverlap >= 0.85f && sim >= 0.72f))) {
                    pairs += DuplicateCandidate(
                        primaryRecord = primary,
                        duplicateRecord = other,
                        similarity = sim.coerceIn(0f, 1f),
                        reason = "High semantic overlap (${(sim * 100).toInt()}%) inside project '${primary.projectId}'"
                    )
                    seenDuplicateIds += other.id
                }
            }
        }
        return pairs.sortedByDescending { it.similarity }
    }

    /**
     * Deterministically extracts atomic memories, decisions, tasks, and verified facts from a
     * structured Markdown document or note without requiring an external cloud LLM.
     */
    fun extractAtomicMemories(record: KnowledgeRecord): List<ExtractedMemoryCandidate> {
        val extracted = mutableListOf<ExtractedMemoryCandidate>()
        val lines = record.content.lines()
            .map { it.trim() }
            .filter { it.length >= 12 && !it.startsWith("---") }

        for (rawLine in lines) {
            val cleaned = rawLine
                .removePrefix("- ")
                .removePrefix("* ")
                .removePrefix("• ")
                .replace(Regex("^\\d+[.)]\\s+"), "")
                .trim()
            if (cleaned.length < 12) continue

            val upper = cleaned.uppercase()
            val candidate = when {
                upper.startsWith("DECISION:") || upper.startsWith("ADR:") -> {
                    val body = cleaned.substringAfter(':').trim()
                    ExtractedMemoryCandidate(
                        title = "Decision: ${body.take(54)}",
                        content = body,
                        type = KnowledgeType.DECISION,
                        epistemicStatus = EpistemicStatus.VERIFIED_FACT,
                        confidence = 0.92f,
                        tags = (record.tags + listOf("decision", "extracted")).distinct()
                    )
                }

                upper.startsWith("TODO:") || upper.startsWith("ACTION:") || cleaned.startsWith("[ ] ") -> {
                    val body = cleaned.removePrefix("[ ] ").substringAfter(':', cleaned.removePrefix("[ ] ")).trim()
                    ExtractedMemoryCandidate(
                        title = "Task: ${body.take(56)}",
                        content = body,
                        type = KnowledgeType.TASK,
                        epistemicStatus = EpistemicStatus.INSTRUCTION,
                        confidence = 0.88f,
                        tags = (record.tags + listOf("task", "extracted")).distinct()
                    )
                }

                upper.startsWith("FACT:") || upper.startsWith("INVARIANT:") || upper.startsWith("RULE:") -> {
                    val body = cleaned.substringAfter(':').trim()
                    val epistemic = if (upper.startsWith("RULE:")) EpistemicStatus.INSTRUCTION else EpistemicStatus.VERIFIED_FACT
                    ExtractedMemoryCandidate(
                        title = body.take(60),
                        content = body,
                        type = KnowledgeType.MEMORY,
                        epistemicStatus = epistemic,
                        confidence = 0.9f,
                        tags = (record.tags + listOf("extracted")).distinct()
                    )
                }

                upper.startsWith("HYPOTHESIS:") || upper.startsWith("OBSERVATION:") -> {
                    val body = cleaned.substringAfter(':').trim()
                    ExtractedMemoryCandidate(
                        title = "Observation: ${body.take(50)}",
                        content = body,
                        type = KnowledgeType.OBSERVATION,
                        epistemicStatus = EpistemicStatus.HYPOTHESIS,
                        confidence = 0.75f,
                        tags = (record.tags + listOf("observation", "extracted")).distinct()
                    )
                }

                rawLine.startsWith("- ") || rawLine.startsWith("* ") -> {
                    ExtractedMemoryCandidate(
                        title = "${record.title.take(28)}: ${cleaned.take(36)}",
                        content = cleaned,
                        type = KnowledgeType.MEMORY,
                        epistemicStatus = record.epistemicStatus,
                        confidence = (record.confidence * 0.95f).coerceIn(0.5f, 0.95f),
                        tags = (record.tags + listOf("extracted")).distinct()
                    )
                }

                else -> null
            }

            if (candidate != null && extracted.none { it.content.equals(candidate.content, ignoreCase = true) }) {
                extracted += candidate
            }
            if (extracted.size >= 12) break
        }
        return extracted
    }

    /**
     * Detects potential factual contradictions between a new/updated record and existing records
     * within the same project by comparing subject similarity + opposing polarity or differing values.
     */
    fun detectConflicts(
        candidate: KnowledgeRecord,
        existing: List<KnowledgeRecord>
    ): List<ConflictRecord> {
        val conflicts = mutableListOf<ConflictRecord>()
        val candidateVec = candidate.embedding.ifEmpty {
            embeddingProvider.embed("${candidate.title} ${candidate.content}")
        }
        val candidateNegated = hasNegation(candidate.content)
        val candidateTitleTokens = tokenize(candidate.title)

        for (other in existing) {
            if (other.id == candidate.id || other.projectId != candidate.projectId) continue
            val otherVec = other.embedding.ifEmpty {
                embeddingProvider.embed("${other.title} ${other.content}")
            }
            val sim = LocalNgramEmbeddingProvider.cosineSimilarity(candidateVec, otherVec)
            val titleOverlap = jaccard(candidateTitleTokens, tokenize(other.title))
            val otherNegated = hasNegation(other.content)

            val polarityConflict = (sim >= 0.42f || titleOverlap >= 0.5f) && (candidateNegated != otherNegated)
            val sameSubjectDifferentContent = titleOverlap >= 0.75f &&
                other.content.trim().lowercase() != candidate.content.trim().lowercase() &&
                sim < 0.92f

            if (polarityConflict || sameSubjectDifferentContent) {
                val reason = if (polarityConflict) {
                    "Opposing polarity detected between '${candidate.title}' and '${other.title}'"
                } else {
                    "Divergent assertion on matching subject '${other.title}' (v${other.version})"
                }
                conflicts += ConflictRecord(
                    id = UUID.randomUUID().toString(),
                    primaryRecordId = other.id,
                    conflictingRecordId = candidate.id,
                    reason = reason,
                    status = ConflictStatus.OPEN,
                    detectedAt = System.currentTimeMillis()
                )
            }
        }
        return conflicts
    }

    fun buildConsolidationSummary(records: List<KnowledgeRecord>): String {
        if (records.isEmpty()) return "No memories available to consolidate."
        val byType = records.groupBy { it.type }
        val topTags = records.flatMap { it.tags }
            .groupingBy { it }
            .eachCount()
            .entries
            .sortedByDescending { it.value }
            .take(8)
            .joinToString(", ") { "#${it.key} (${it.value})" }

        return buildString {
            appendLine("# Consolidated Knowledge Brief")
            appendLine()
            appendLine("- Records analyzed: ${records.size}")
            appendLine("- Distribution: ${byType.entries.joinToString(", ") { "${it.key.label}: ${it.value.size}" }}")
            if (topTags.isNotBlank()) appendLine("- Dominant topics: $topTags")
            appendLine()
            appendLine("## Key Verified Facts & Decisions")
            records
                .sortedByDescending { it.confidence }
                .take(10)
                .forEach { rec ->
                    appendLine("- [${rec.epistemicStatus.label}] **${rec.title}**: ${rec.content.lineSequence().firstOrNull().orEmpty().take(160)}")
                }
        }
    }

    private fun hasNegation(text: String): Boolean {
        val words = tokenize(text)
        return words.any { it in negationMarkers }
    }

    private fun tokenize(text: String): Set<String> =
        text.lowercase()
            .replace(Regex("[^a-z0-9'\\s]"), " ")
            .split(Regex("\\s+"))
            .filter { it.length >= 2 }
            .toSet()

    private fun jaccard(a: Set<String>, b: Set<String>): Float {
        if (a.isEmpty() || b.isEmpty()) return 0f
        val intersection = a.intersect(b).size.toFloat()
        val union = a.union(b).size.toFloat()
        return if (union == 0f) 0f else intersection / union
    }
}
