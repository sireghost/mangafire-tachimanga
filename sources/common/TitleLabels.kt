package eu.kanade.tachiyomi.extension.en.websource

import java.text.Normalizer
import java.util.Locale

private val whitespace = Regex("""[\s\p{Z}\u200B]+""")
internal val punctuation = Regex("""[^\p{L}\p{M}\p{N}]+""")
internal val tagSeparators = Regex("""[\s\p{Z}_,&/·–—-]+""")
internal fun canonical(value: String) = Normalizer.normalize(value, Normalizer.Form.NFKC)
    .lowercase(Locale.ROOT).replace(whitespace, " ").trim()

// Joining two listings needs a much smaller vocabulary than cleaning up
// a query from a different source. Never discard arbitrary parenthetical text.
internal val mergeEditionTag = setOf(
    "18+", "19+", "r18", "r18+", "r 18", "r 18+",
    "official", "lezhin official", "uncensored", "lezhin uncensored", "unofficial",
    "fan", "fan edition", "official uncensored", "uncensored official",
    "unofficial uncensored", "uncensored unofficial", "uncensored fan",
    "uncensored fan edition", "fan uncensored", "fan uncensored edition",
    "official fan", "official fan edition",
)
private val labelWords = setOf("official", "unofficial", "fan", "uncensored")
private val ratingWords = setOf("adult", "mature", "explicit", "nsfw", "manhwa", "webtoon", "18+", "19+",
    "r18", "r18+", "r19", "r19+")
private val qualifiers = setOf("version", "ver.", "ver", "edition", "release", "translation", "english", "lezhin")
private val ageSpacing = Regex("""\br\s+(?=1[89]\b)|(?<=1[89])\s+(?=\+)""")

// Each word must be part of a recognized label. A subtitle such as
// "(The Official Guide)" contains "official" but is still part of the name.
private fun readLabel(value: String, strict: Boolean, labels: MutableSet<String>?): Boolean {
    val tag = canonical(value).replace(tagSeparators, " ").trim()
    if (strict && tag !in mergeEditionTag) return false
    val words = tag.replace(ageSpacing) { if (it.value.startsWith('r')) "r" else "" }.split(' ')
    if (!strict && tag !in mergeEditionTag) {
        if (words.none { it in labelWords || it in ratingWords } ||
            words.any { it !in labelWords && it !in ratingWords && it !in qualifiers }) return false
    }
    if (labels != null) words.filterTo(labels) { it in labelWords }
    return true
}

private fun withoutLabels(value: String, strict: Boolean, labels: MutableSet<String>? = null): String {
    val name = value.replace(whitespace, " ").trim()
    var start = 0
    var end = name.length
    // Strip adjacent tags from the two edges only. Do not remove words or
    // bracketed phrases in the middle, even if they look like a rating.
    while (start < end && (name[start] == '[' || name[start] == '(')) {
        val close = name.indexOf(if (name[start] == '[') ']' else ')', start + 1)
        if (close - start !in 2..97 || !readLabel(name.substring(start + 1, close), strict, labels)) break
        start = close + 1
        if (start < end && name[start] == ' ') start++
    }
    while (end > start && (name[end - 1] == ']' || name[end - 1] == ')')) {
        val open = name.lastIndexOf(if (name[end - 1] == ']') '[' else '(', end - 2)
        if (open < start || end - open !in 3..98 || !readLabel(name.substring(open + 1, end - 1), strict, labels)) break
        end = open
        if (end > start && name[end - 1] == ' ') end--
    }
    return if (start == end) name else name.substring(start, end)
}

internal fun searchTitle(value: String) = withoutLabels(value, strict = false)
internal fun matchKey(value: String) = canonical(searchTitle(value)).replace(punctuation, "")
internal fun mergeNormalizedTitle(value: String) = withoutLabels(value, strict = true)
internal fun exactMergeKey(value: String) = canonical(mergeNormalizedTitle(value))
internal fun editionLabels(title: String, strict: Boolean = false): Set<String> {
    val labels = linkedSetOf<String>()
    withoutLabels(title, strict, labels)
    return labels
}
