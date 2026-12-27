package eu.kanade.tachiyomi.extension.all.mangafireweb

import android.app.Application
import android.content.SharedPreferences
import androidx.preference.ListPreference
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreferenceCompat
import org.json.JSONObject
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

private const val RATING = "content_rating"
private const val VOLUMES = "prefer_volumes"
private const val MERGE = "merge_duplicates"
private const val MERGE_TITLES = "merge_title_variants"
private const val OFFICIAL = "prefer_official"
private const val FAST = "fast_refresh"
private const val RETRY = "targeted_search"
private const val ALIASES = "show_aliases"

internal data class ChapterOptions(
    val volumes: Boolean = false,
    val merge: Boolean = false,
    val official: Boolean = false,
    val fast: Boolean = true,
) {
    // Reuse a history only if its visible release choices still apply. The
    // default retains the 1.6.9 marker so upgrades do not need a full rescan.
    val historyKey: String
        get() = (if (volumes) "v" else "") + when {
            !merge -> ""
            official -> "o"
            else -> "u"
        }

    fun applyTo(request: JSONObject) {
        request.put("preferVolumes", volumes)
        request.put("mergeDuplicates", merge)
        request.put("preferOfficial", official)
    }
}

internal class SourceSettings(sourceId: Long) {
    // This is the same per-source store Tachimanga attaches to its screen.
    private val saved: SharedPreferences = Injekt.get<Application>()
        .getSharedPreferences("source_$sourceId", 0) // MODE_PRIVATE in Android's API

    val rating: String
        get() = saved.getString(RATING, ALL_RATINGS)?.takeIf { it in contentRatings.values } ?: ALL_RATINGS
    val targetedSearch: Boolean get() = saved.getBoolean(RETRY, true)
    val mergeTitles: Boolean get() = saved.getBoolean(MERGE_TITLES, false)
    val showAliases: Boolean get() = saved.getBoolean(ALIASES, false)

    fun chapters() = ChapterOptions(
        volumes = saved.getBoolean(VOLUMES, false),
        merge = saved.getBoolean(MERGE, false),
        official = saved.getBoolean(OFFICIAL, false),
        fast = saved.getBoolean(FAST, true),
    )

    fun populate(screen: PreferenceScreen) {
        screen.addPreference(ListPreference(screen.context).apply {
            key = RATING
            title = "Content rating"
            summary = "Default for Popular, Latest, search and migration. Filters can override it for one search."
            entries = contentRatings.keys.toTypedArray()
            entryValues = contentRatings.values.toTypedArray()
            setDefaultValue(ALL_RATINGS)
        })

        fun toggle(id: String, label: String, help: String, default: Boolean = false) {
            screen.addPreference(SwitchPreferenceCompat(screen.context).apply {
                key = id
                title = label
                summary = help
                setDefaultValue(default)
            })
        }

        toggle(VOLUMES, "Prefer volume releases",
            "After refresh, show chapters with a volume label. Keep all chapters if none have a volume.")
        toggle(MERGE, "Merge duplicate chapters",
            "After refresh, keep one release when official and unofficial versions share a chapter number.")
        toggle(MERGE_TITLES, "Merge title variants",
            "After refresh, combine matching official, uncensored and alternate editions into one title.")
        toggle(OFFICIAL, "Prefer official chapters",
            "When merging, choose official releases first. Off prefers unofficial releases.")
        toggle(FAST, "Fast chapter refresh",
            "Check new releases and reuse matching history for up to 24 hours. Turn off to reload every page.", true)
        toggle(RETRY, "Retry missing titles",
            "With All ratings, also check 18+ results when a title is missing from the first search page.", true)
        toggle(ALIASES, "Include alternative titles",
            "Show MangaFire's other names below the synopsis after refreshing a title.")
    }
}
