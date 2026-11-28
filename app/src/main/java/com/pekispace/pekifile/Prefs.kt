package com.pekispace.pekifile

import android.content.Context

class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("pekifile", Context.MODE_PRIVATE)

    var showHidden: Boolean
        get() = sp.getBoolean("hidden", false)
        set(v) = sp.edit().putBoolean("hidden", v).apply()

    /** 0 název, 1 velikost, 2 datum, 3 typ */
    var sortMode: Int
        get() = sp.getInt("sort", 0)
        set(v) = sp.edit().putInt("sort", v).apply()

    var sortDesc: Boolean
        get() = sp.getBoolean("desc", false)
        set(v) = sp.edit().putBoolean("desc", v).apply()

    /**
     * 0 dvě obrazovky (přejíždění), 1 vedle sebe, 2 nad sebou, 3 jeden panel.
     * Výchozí převezme staré nastavení „Dva panely“.
     */
    var layoutMode: Int
        get() = sp.getInt(
            "layout",
            when {
                !sp.getBoolean("dual", false) -> 0
                sp.getBoolean("stacked", false) -> 2
                else -> 1
            }
        )
        set(v) = sp.edit().putInt("layout", v).apply()

    var grid: Boolean
        get() = sp.getBoolean("grid", false)
        set(v) = sp.edit().putBoolean("grid", v).apply()

    var wrap: Boolean
        get() = sp.getBoolean("wrap", true)
        set(v) = sp.edit().putBoolean("wrap", v).apply()

    /** 0 podle systému, 1 světlý, 2 tmavý */
    var theme: Int
        get() = sp.getInt("theme", 0)
        set(v) = sp.edit().putInt("theme", v).apply()

    /** 0 poslední složka, 1 interní úložiště, 2 pevná složka [startPath] */
    var startMode: Int
        get() = sp.getInt("startMode", 0)
        set(v) = sp.edit().putInt("startMode", v).apply()

    var startPath: String?
        get() = sp.getString("startPath", null)
        set(v) = sp.edit().putString("startPath", v).apply()

    var editorSuggestions: Boolean
        get() = sp.getBoolean("editorSugg", true)
        set(v) = sp.edit().putBoolean("editorSugg", v).apply()

    var askedNotifications: Boolean
        get() = sp.getBoolean("askedNotif", false)
        set(v) = sp.edit().putBoolean("askedNotif", v).apply()

    var lastPath1: String?
        get() = sp.getString("path1", null)
        set(v) = sp.edit().putString("path1", v).apply()

    var lastPath2: String?
        get() = sp.getString("path2", null)
        set(v) = sp.edit().putString("path2", v).apply()

    var bookmarks: List<String>
        get() = sp.getString("bookmarks", "")!!.split('\n').filter { it.isNotEmpty() }
        set(v) = sp.edit().putString("bookmarks", v.joinToString("\n")).apply()
}
