package eu.kanade.tachiyomi.extension.en.websource

// Inspect the raw address before HttpUrl can normalize dot segments. This
// runs for every release, often twice when an HTML list is read directly.
internal fun unsafePath(raw: String): Boolean {
    for (i in raw.indices) {
        when (raw[i]) {
            in '\u0000'..' ', '\\', '|' -> return true
            '%' -> if (i + 2 < raw.length) {
                val low = raw[i + 2].lowercaseChar()
                if (raw[i + 1] == '2' && (low == 'f' || low == 'e') ||
                    raw[i + 1] == '5' && low == 'c') return true
            }
            '/' -> if (i + 1 < raw.length && raw[i + 1] == '.') {
                val after = if (i + 2 < raw.length && raw[i + 2] == '.') i + 3 else i + 2
                if (after == raw.length || raw[after] == '/') return true
            }
        }
    }
    return false
}
