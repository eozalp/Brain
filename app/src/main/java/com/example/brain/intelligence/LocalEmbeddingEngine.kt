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
 * Deterministic local hashed token + character trigram vector embedder (64 dimensions).
 * Works completely offline on Android with sub-millisecond latency and zero cloud API calls.
 */
class LocalNgramEmbeddingProvider(
    override val dimensions: Int = 64
) : EmbeddingProvider {
    override val providerId: String = "builtin-local-ngram-v1"

    override fun embed(text: String): List<Float> {
        val vec = FloatArray(dimensions)
        val normalized = text.lowercase().replace(Regex("[^a-z0-9_\\s-]"), " ")
        val tokens = normalized.split(Regex("\\s+")).filter { it.length >= 2 }
        if (tokens.isEmpty()) return vec.toList()

        for (token in tokens) {
            addFeature(vec, "w:$token", 1.5f)
            if (token.length >= 3) {
                for (i in 0..token.length - 3) {
                    val trigram = token.substring(i, i + 3)
                    addFeature(vec, "g:$trigram", 0.5f)
                }
            }
        }
        // Bigrams for semantic phrase locality
        for (i in 0 until tokens.size - 1) {
            addFeature(vec, "b:${tokens[i]}_${tokens[i + 1]}", 1.0f)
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
