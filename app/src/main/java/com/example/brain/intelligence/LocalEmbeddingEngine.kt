package com.example.brain.intelligence

import kotlin.math.sqrt

/**
 * Pluggable embedding interface so BRAIN runs 100% locally without any mandatory cloud AI provider,
 * while supporting external or ONNX embedding plugins in future phases.
 */
interface EmbeddingProvider {
    val providerId: String
    val dimensions: Int
    fun embed(text: String): List<Float>
}

/**
 * Deterministic local hashed token + stemmed word + character 4-gram vector embedder (256 dimensions).
 * Filters English stop-words and emphasizes rare/specific terms + word stems so unrelated queries
 * collapse near 0.0 cosine similarity instead of suffering 64-dim trigram anisotropy.
 */
class LocalNgramEmbeddingProvider(
    override val dimensions: Int = 256
) : EmbeddingProvider {
    override val providerId: String = "builtin-local-ngram-v2"

    override fun embed(text: String): List<Float> {
        val vec = FloatArray(dimensions)
        val normalized = text.lowercase().replace(Regex("[^a-z0-9_\\s-]"), " ")
        val rawTokens = normalized.split(Regex("\\s+")).filter { it.length >= 2 }
        val tokens = rawTokens.filterNot { it in STOP_WORDS }
        if (tokens.isEmpty()) return vec.toList()

        for (token in tokens) {
            // High-specificity identifiers (numbers, dashes, underscores, long words) carry stronger signal
            val hasSpecial = token.any { it.isDigit() || it == '-' || it == '_' }
            val wordWeight = when {
                hasSpecial -> 2.8f
                token.length >= 7 -> 2.0f
                else -> 1.6f
            }
            addFeature(vec, "w:$token", wordWeight)

            val stem = lightStem(token)
            if (stem != token && stem.length >= 3) {
                addFeature(vec, "s:$stem", wordWeight * 0.85f)
            }

            // Use 4-grams (not common 3-grams) with low weight so typos match without causing English-wide anisotropy
            if (token.length >= 5) {
                for (i in 0..token.length - 4) {
                    val quad = token.substring(i, i + 4)
                    addFeature(vec, "q:$quad", 0.35f)
                }
            } else if (token.length == 4) {
                addFeature(vec, "q:$token", 0.35f)
            }
        }
        // Bigrams for semantic phrase locality
        for (i in 0 until tokens.size - 1) {
            addFeature(vec, "b:${lightStem(tokens[i])}_${lightStem(tokens[i + 1])}", 1.2f)
        }

        val norm = sqrt(vec.fold(0.0) { acc, v -> acc + (v * v) }.toFloat())
        if (norm > 0f) {
            for (i in vec.indices) {
                vec[i] = vec[i] / norm
            }
        }
        return vec.toList()
    }

    private fun addFeature(vec: FloatArray, feature: String, weight: Float) {
        val h = fnv1a32(feature)
        val bucket = ((h shr 1) % dimensions.toUInt()).toInt()
        val sign = if ((h and 1u) == 0u) 1f else -1f
        vec[bucket] += sign * weight
    }

    private fun fnv1a32(input: String): UInt {
        var hash = 0x811c9dc5u
        for (ch in input) {
            hash = hash xor ch.code.toUInt()
            hash *= 0x01000193u
        }
        return hash
    }

    companion object {
        val STOP_WORDS: Set<String> = setOf(
            "the", "and", "for", "that", "this", "with", "from", "are", "was", "were",
            "have", "has", "had", "not", "but", "what", "when", "where", "which", "who",
            "how", "can", "could", "should", "would", "will", "into", "about", "our", "your",
            "they", "them", "their", "there", "then", "than", "also", "just", "only", "very",
            "use", "using", "used", "make", "made", "does", "did", "been", "being", "into",
            "over", "under", "more", "most", "some", "any", "all", "each", "other", "such",
            "select", "drop", "table", "where", "null", "true", "false"
        )

        fun lightStem(token: String): String {
            if (token.length <= 4) return token
            return when {
                token.endsWith("ation") && token.length > 7 -> token.dropLast(5)
                token.endsWith("tions") && token.length > 7 -> token.dropLast(4)
                token.endsWith("ing") && token.length > 6 -> token.dropLast(3)
                token.endsWith("ied") && token.length > 5 -> token.dropLast(3) + "y"
                token.endsWith("ies") && token.length > 5 -> token.dropLast(3) + "y"
                token.endsWith("ed") && token.length > 5 -> token.dropLast(2)
                token.endsWith("es") && token.length > 5 -> token.dropLast(2)
                token.endsWith("s") && !token.endsWith("ss") && token.length > 4 -> token.dropLast(1)
                else -> token
            }
        }

        fun cosineSimilarity(a: List<Float>, b: List<Float>): Float {
            if (a.isEmpty() || b.isEmpty() || a.size != b.size) return 0f
            var dot = 0f
            var normA = 0f
            var normB = 0f
            for (i in a.indices) {
                dot += a[i] * b[i]
                normA += a[i] * a[i]
                normB += b[i] * b[i]
            }
            val denom = sqrt(normA) * sqrt(normB)
            return if (denom > 0f) (dot / denom).coerceIn(0f, 1f) else 0f
        }
    }
}
