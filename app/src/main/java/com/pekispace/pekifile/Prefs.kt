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

    var dualPane: Boolean
        get() = sp.getBoolean("dual", false)
        set(v) = sp.edit().putBoolean("dual", v).apply()

    /** Dva panely na výšku nad sebou místo vedle sebe. */
    var stacked: Boolean
        get() = sp.getBoolean("stacked", false)
        set(v) = sp.edit().putBoolean("stacked", v).apply()

    var grid: Boolean
        get() = sp.getBoolean("grid", false)
        set(v) = sp.edit().putBoolean("grid", v).apply()

    var wrap: Boolean
        get() = sp.getBoolean("wrap", true)
        set(v) = sp.edit().putBoolean("wrap", v).apply()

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
