package android.content

// Match the Android preference calls made by Tachimanga's Preference.java.
open class Context {
    private val stores = mutableMapOf<String, SharedPreferences>()
    fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
        check(mode == 0)
        return stores.getOrPut(name) { MemoryStore() }
    }
}

interface SharedPreferences {
    fun getString(key: String, fallback: String?): String?
    fun getBoolean(key: String, fallback: Boolean): Boolean
    fun edit(): Editor
    interface Editor {
        fun putString(key: String, value: String): Editor
        fun putBoolean(key: String, value: Boolean): Editor
        fun apply()
    }
}

private class MemoryStore : SharedPreferences, SharedPreferences.Editor {
    private val values = mutableMapOf<String, Any>()
    override fun getString(key: String, fallback: String?) = values[key] as? String ?: fallback
    override fun getBoolean(key: String, fallback: Boolean) = values[key] as? Boolean ?: fallback
    override fun edit() = this
    override fun putString(key: String, value: String) = also { values[key] = value }
    override fun putBoolean(key: String, value: Boolean) = also { values[key] = value }
    override fun apply() = Unit
}
