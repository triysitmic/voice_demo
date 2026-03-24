package com.example.myapplication.transcription

object TranscriptTextFormatter {

    fun normalizePartial(text: String): String {
        val cleaned = text.trim()
        if (cleaned.isBlank()) return ""
        val normalized = normalizeWhitespace(cleaned)
        return if (containsCjk(normalized)) {
            normalized
                .removeSpacesBetweenCjk()
                .normalizeChinesePunctuation()
                .trim()
        } else {
            normalized
        }
    }

    fun normalizeFinal(text: String, autoPunctuation: Boolean): String {
        val normalized = normalizePartial(text)
        if (normalized.isBlank()) return ""
        val corrected = applyDomainCorrections(normalized)
        return if (containsCjk(corrected)) {
            corrected
                .withChineseSentenceEnding(autoPunctuation)
                .normalizeChinesePunctuation()
                .trim()
        } else {
            corrected.withLatinSentenceEnding(autoPunctuation)
        }
    }

    fun joinSegments(segments: List<String>): String {
        val values = segments.map(::normalizePartial).filter(String::isNotBlank)
        if (values.isEmpty()) return ""
        val cjk = values.any(::containsCjk)
        return values.joinToString(separator = if (cjk) "" else " ").trim()
    }

    fun containsCjk(text: String): Boolean {
        return text.any { it.code in 0x4E00..0x9FFF }
    }

    private fun normalizeWhitespace(text: String): String {
        return text.replace(Regex("\\s+"), " ").trim()
    }

    private fun String.removeSpacesBetweenCjk(): String {
        return replace(Regex("(?<=[\\u4E00-\\u9FFF])\\s+(?=[\\u4E00-\\u9FFF])"), "")
            .replace(Regex("\\s+([，。！？；：])"), "$1")
            .replace(Regex("([（《【“])\\s+"), "$1")
            .replace(Regex("\\s+([）》】”])"), "$1")
    }

    private fun String.normalizeChinesePunctuation(): String {
        return replace(",", "，")
            .replace(";", "；")
            .replace(":", "：")
            .replace("!", "！")
            .replace("?", "？")
            .replace(Regex("\\.{2,}"), "。")
            .replace(".", "。")
            .replace(Regex("[，]{2,}"), "，")
            .replace(Regex("[。]{2,}"), "。")
            .replace(Regex("[！]{2,}"), "！")
            .replace(Regex("[？]{2,}"), "？")
    }

    private fun String.withChineseSentenceEnding(enabled: Boolean): String {
        if (!enabled) return this
        return if (lastOrNull() in listOf('。', '！', '？', '，', '；', '：')) {
            this
        } else {
            "$this。"
        }
    }

    private fun String.withLatinSentenceEnding(enabled: Boolean): String {
        if (!enabled || isBlank()) return trim()
        val trimmed = trim()
        return if (trimmed.lastOrNull() in listOf('.', '!', '?', ',', ';', ':')) {
            trimmed
        } else {
            "$trimmed."
        }
    }

    private fun applyDomainCorrections(text: String): String {
        if (text.isBlank()) return text
        return domainCorrections.entries.fold(text) { current, (wrong, correct) ->
            current.replace(wrong, correct)
        }
    }

    private val domainCorrections = linkedMapOf(
        "厅写" to "听写",
        "听些" to "听写",
        "停写" to "听写",
        "语音转文子" to "语音转文字",
        "语音转蚊子" to "语音转文字",
        "转录成文子" to "转录成文字",
        "实时字幕去" to "实时字幕区",
        "试试字幕区" to "实时字幕区",
        "标点符后" to "标点符号",
        "标点服号" to "标点符号",
        "德普格拉姆" to "Deepgram",
        "低谱格拉姆" to "Deepgram",
        "低格拉姆" to "Deepgram",
        "kotlin" to "Kotlin",
        "compose" to "Compose",
        "markdown" to "Markdown",
        "android" to "Android",
    )
}
