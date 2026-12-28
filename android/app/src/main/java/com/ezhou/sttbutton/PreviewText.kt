package com.ezhou.sttbutton

class PreviewWord(val text: String, val startS: Double)

/**
 * The streaming model's words for the audio no decode has covered, which a take written into its field shows
 * after its settled text. The engine and the preview thread both feed it; [onChange] runs on the feeding thread.
 */
class PreviewText {
    @Volatile var onChange: (() -> Unit)? = null
    private var hypothesis = emptyList<PreviewWord>()
    private var coveredS = 0.0
    private var heard = ""

    fun preview(words: List<PreviewWord>) = update { hypothesis = words }

    /** Decodes have covered the audio up to [endS]; [raw] is the text they heard. */
    fun covered(endS: Double, raw: String) = update {
        coveredS = maxOf(coveredS, endS)
        heard = raw
    }

    @Synchronized
    fun text(): String = Pipeline.dropOverlap(heard, hypothesis.filter { it.startS >= coveredS }.joinToString(" ") { it.text })

    private fun update(change: () -> Unit) {
        synchronized(this) { change() }
        onChange?.invoke()
    }

    companion object {
        /** Mirrors `stt_button.bubble.words_from_tokens`: a token that starts with a space starts a word. */
        fun wordsFromTokens(tokens: Array<String>, timestamps: FloatArray): List<PreviewWord> {
            val words = mutableListOf<Pair<StringBuilder, Double>>()
            for ((i, token) in tokens.withIndex()) {
                if (token.startsWith(" ") || words.isEmpty()) words += StringBuilder(token.trim()) to timestamps[i].toDouble()
                else words.last().first.append(token)
            }
            return words.filter { it.first.isNotEmpty() }.map { PreviewWord(it.first.toString(), it.second) }
        }
    }
}
