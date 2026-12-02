package com.example.brain.storage

import com.example.brain.core.model.EpistemicStatus
import com.example.brain.core.model.KnowledgeRecord
import com.example.brain.core.model.KnowledgeType
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory

data class ParsedImportRecord(
    val projectId: String,
    val folder: String,
    val category: String,
    val title: String,
    val content: String,
    val type: KnowledgeType,
    val epistemicStatus: EpistemicStatus,
    val source: String,
    val confidence: Float,
    val tags: List<String>
)

/**
 * Pure-Kotlin bidirectional Markdown (YAML frontmatter) and portable JSON knowledge codec.
 * Supports single Markdown notes, multi-document Brain Markdown bundles, and portable JSON arrays.
 */
object KnowledgeTransferCodec {
    const val BUNDLE_DELIMITER = "\n\n<!-- BRAIN_DOC_SEPARATOR -->\n\n"

    private val moshi: Moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    private val mapType = Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java)
    private val listMapType = Types.newParameterizedType(List::class.java, mapType)

    fun exportRecordMarkdown(record: KnowledgeRecord): String = buildString {
        appendLine("---")
        appendLine("id: ${record.id}")
        appendLine("title: ${record.title.replace("\n", " ")}")
        appendLine("project: ${record.projectId}")
        appendLine("folder: ${record.folder}")
        appendLine("category: ${record.category}")
        appendLine("type: ${record.type.name}")
        appendLine("epistemic_status: ${record.epistemicStatus.name}")
        appendLine("confidence: ${record.confidence}")
        appendLine("source: ${record.source}")
        appendLine("originating_agent: ${record.originatingAgent}")
        appendLine("version: ${record.version}")
        appendLine("tags: [${record.tags.joinToString(", ")}]")
        appendLine("---")
        appendLine()
        append(record.content)
    }

    fun exportMarkdownBundle(records: List<KnowledgeRecord>): String {
        if (records.isEmpty()) return ""
        return records.joinToString(BUNDLE_DELIMITER) { exportRecordMarkdown(it) }
    }

    fun parseMarkdownBundle(
        rawMarkdown: String,
        defaultProjectId: String = "default",
        fallbackTitle: String = "Imported Note"
    ): List<ParsedImportRecord> {
        val trimmed = rawMarkdown.trim()
        if (trimmed.isEmpty()) return emptyList()

        val chunks = if (trimmed.contains("<!-- BRAIN_DOC_SEPARATOR -->")) {
            trimmed.split(Regex("\\s*<!--\\s*BRAIN_DOC_SEPARATOR\\s*-->\\s*"))
                .map { it.trim() }
                .filter { it.isNotEmpty() }
        } else {
            listOf(trimmed)
        }

        return chunks.mapIndexed { index, chunk ->
            parseSingleMarkdown(
                chunk = chunk,
                defaultProjectId = defaultProjectId,
                fallbackTitle = if (chunks.size > 1) "$fallbackTitle #${index + 1}" else fallbackTitle
            )
        }
    }

    private fun parseSingleMarkdown(
        chunk: String,
        defaultProjectId: String,
        fallbackTitle: String
    ): ParsedImportRecord {
        val meta = mutableMapOf<String, String>()
        var body = chunk

        if (chunk.startsWith("---\n") || chunk.startsWith("---\r\n")) {
            val endMarkerIdx = chunk.indexOf("\n---", startIndex = 3)
            if (endMarkerIdx > 0) {
                val frontmatter = chunk.substring(3, endMarkerIdx).trim()
                frontmatter.lines().forEach { line ->
                    val colon = line.indexOf(':')
                    if (colon > 0) {
                        val k = line.substring(0, colon).trim().lowercase()
                        val v = line.substring(colon + 1).trim()
                        meta[k] = v
                    }
                }
                body = chunk.substring(endMarkerIdx + 4).trimStart('\r', '\n')
            }
        }

        val headingTitle = body.lines().firstOrNull { it.trimStart().startsWith("# ") }
            ?.trimStart()?.removePrefix("# ")?.trim()
        val title = meta["title"]?.takeIf { it.isNotBlank() }
            ?: headingTitle?.takeIf { it.isNotBlank() }
            ?: fallbackTitle

        val rawTags = meta["tags"].orEmpty().trim().removePrefix("[").removeSuffix("]")
        val tags = rawTags.split(",").map { it.trim().trim('"', '\'') }.filter { it.isNotBlank() }

        val type = meta["type"]?.let { runCatching { KnowledgeType.valueOf(it.uppercase()) }.getOrNull() }
            ?: KnowledgeType.DOCUMENT
        val epistemic = meta["epistemic_status"]?.let { runCatching { EpistemicStatus.valueOf(it.uppercase()) }.getOrNull() }
            ?: EpistemicStatus.VERIFIED_FACT
        val confidence = meta["confidence"]?.toFloatOrNull()?.coerceIn(0.1f, 1f) ?: 0.85f

        return ParsedImportRecord(
            projectId = meta["project"]?.takeIf { it.isNotBlank() } ?: defaultProjectId,
            folder = meta["folder"]?.takeIf { it.isNotBlank() } ?: "/imports",
            category = meta["category"]?.takeIf { it.isNotBlank() } ?: "imported",
            title = title,
            content = body,
            type = type,
            epistemicStatus = epistemic,
            source = meta["source"]?.takeIf { it.isNotBlank() } ?: "markdown-import",
            confidence = confidence,
            tags = tags
        )
    }

    /**
     * Parses portable JSON knowledge bundles: either a JSON array `[ { title, content, ... } ]`
     * or an object `{ "records": [ ... ] }`.
     */
    fun parsePortableJson(
        rawJson: String,
        defaultProjectId: String = "default"
    ): List<ParsedImportRecord> {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) return emptyList()

        val rawItems: List<Map<String, Any?>> = when {
            trimmed.startsWith("[") -> {
                runCatching {
                    moshi.adapter<List<Map<String, Any?>>>(listMapType).fromJson(trimmed).orEmpty()
                }.getOrDefault(emptyList())
            }

            trimmed.startsWith("{") -> {
                val root = runCatching {
                    moshi.adapter<Map<String, Any?>>(mapType).fromJson(trimmed)
                }.getOrNull() ?: return emptyList()
                @Suppress("UNCHECKED_CAST")
                val recordsField = root["records"] as? List<Map<String, Any?>>
                recordsField ?: listOf(root)
            }

            else -> emptyList()
        }

        return rawItems.mapNotNull { item ->
            val title = item["title"]?.toString()?.trim().orEmpty()
            val content = item["content"]?.toString().orEmpty()
            if (title.isBlank() && content.isBlank()) return@mapNotNull null

            val tags = when (val t = item["tags"]) {
                is List<*> -> t.mapNotNull { it?.toString()?.trim() }.filter { it.isNotBlank() }
                is String -> t.split(",").map { it.trim() }.filter { it.isNotBlank() }
                else -> emptyList()
            }
            val typeStr = (item["type"] ?: item["knowledgeType"])?.toString()?.uppercase()
            val epistemicStr = (item["epistemic_status"] ?: item["epistemicStatus"])?.toString()?.uppercase()

            ParsedImportRecord(
                projectId = (item["project_id"] ?: item["projectId"])?.toString()?.takeIf { it.isNotBlank() } ?: defaultProjectId,
                folder = item["folder"]?.toString()?.takeIf { it.isNotBlank() } ?: "/imports",
                category = item["category"]?.toString()?.takeIf { it.isNotBlank() } ?: "imported",
                title = title.ifBlank { "Imported Record" },
                content = content,
                type = typeStr?.let { runCatching { KnowledgeType.valueOf(it) }.getOrNull() } ?: KnowledgeType.DOCUMENT,
                epistemicStatus = epistemicStr?.let { runCatching { EpistemicStatus.valueOf(it) }.getOrNull() } ?: EpistemicStatus.VERIFIED_FACT,
                source = item["source"]?.toString()?.takeIf { it.isNotBlank() } ?: "json-import",
                confidence = item["confidence"]?.toString()?.toFloatOrNull()?.coerceIn(0.1f, 1f) ?: 0.85f,
                tags = tags
            )
        }
    }
}
