package io.github.segiter.freeconnect

import java.io.InputStream

sealed interface ImportResult {
    data class Compatible(val position: Int) : ImportResult
    data class Reference(val ruleCount: Int, val options: List<String>) : ImportResult
    data object Invalid : ImportResult
}

object ZapretImport {
    private const val limit = 64 * 1024
    private val option = Regex("""(?:^|\s)--([a-z0-9-]+)(?:=("[^"]*"|[^\s]+))?""")
    private val supported = setOf("filter-tcp", "dpi-desync", "dpi-desync-split-pos")

    fun read(stream: InputStream): ImportResult {
        val bytes = ByteArray(limit + 1)
        var copied = 0
        while (copied < bytes.size) {
            val count = stream.read(bytes, copied, bytes.size - copied)
            if (count < 0) break
            copied += count
        }
        if (copied > limit) return ImportResult.Invalid
        return parse(String(bytes, 0, copied, Charsets.UTF_8))
    }

    fun parse(source: String): ImportResult {
        if (source.length > limit || source.contains('\u0000')) return ImportResult.Invalid
        val lines = source.trimStart('\uFEFF').lineSequence()
            .map(String::trim)
            .filterNot { it.isBlank() || it.startsWith("::") || it.startsWith("#") ||
                it.startsWith("rem ", ignoreCase = true) }
            .toList()
        val rules = lines.joinToString(" ").replace(Regex("""\^\s+"""), " ")
        val matches = option.findAll(rules).toList()
        if (matches.none { it.groupValues[1].startsWith("dpi-desync") }) return ImportResult.Invalid

        val flags = matches.map { it.groupValues[1] }
        val values = matches.associate { it.groupValues[1] to it.groupValues[2] }
        val position = values["dpi-desync-split-pos"]?.toIntOrNull()?.takeIf { it in 1..512 }
        val plainOptions = option.replace(rules, "").isBlank()
        if (plainOptions && flags.size == 3 && flags.toSet() == supported &&
            values["filter-tcp"] == "443" && values["dpi-desync"] == "multisplit" && position != null
        ) {
            return ImportResult.Compatible(position)
        }

        return ImportResult.Reference(
            ruleCount = 1 + flags.count { it == "new" },
            options = flags.filterNot { it in supported || it == "new" }.distinct().take(6)
        )
    }
}
