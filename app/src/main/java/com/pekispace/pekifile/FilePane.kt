package com.pekispace.pekifile

import android.graphics.Color
import android.graphics.Typeface
import android.os.StatFs
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.view.doOnNextLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.color.MaterialColors
import java.io.File
import java.text.Collator
import java.util.Locale

/** Jeden panel se seznamem souborů. Aktivita má dva. */
class FilePane(private val act: MainActivity, val root: View) : FileAdapter.Listener {
    private val header: View = root.findViewById(R.id.paneHeader)
    private val crumbs: LinearLayout = root.findViewById(R.id.crumbs)
    private val crumbScroll: HorizontalScrollView = root.findViewById(R.id.crumbScroll)
    private val status: TextView = root.findViewById(R.id.status)
    private val list: RecyclerView = root.findViewById(R.id.list)
    private val empty: TextView = root.findViewById(R.id.empty)
    private val loading: ProgressBar = root.findViewById(R.id.loading)
    private val lm = LinearLayoutManager(act)

    val adapter = FileAdapter(this)
    var currentDir: File = File("/")
        private set

    /** Nenull = zobrazuje se výsledek hledání / analýzy místo obsahu složky. */
    var virtualTitle: String? = null
        private set

    private val history = ArrayList<File>()
    private val scrollMemory = HashMap<String, Int>()
    private var token = 0

    init {
        list.layoutManager = lm
        list.adapter = adapter
        list.addOnItemTouchListener(object : RecyclerView.SimpleOnItemTouchListener() {
            override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
                if (e.actionMasked == MotionEvent.ACTION_DOWN) act.setActive(this@FilePane)
                return false
            }
        })
        header.setOnClickListener { act.setActive(this) }
        root.findViewById<View>(R.id.upBtn).setOnClickListener {
            act.setActive(this)
            up()
        }
    }

    fun setStart(dir: File) {
        currentDir = dir
    }

    fun setActive(active: Boolean) {
        header.setBackgroundColor(
            if (active) MaterialColors.getColor(header, com.google.android.material.R.attr.colorSecondaryContainer)
            else Color.TRANSPARENT
        )
    }

    fun navigate(dir: File) {
        if (virtualTitle == null && dir.path == currentDir.path) {
            refresh()
            return
        }
        rememberScroll()
        history.add(currentDir)
        if (history.size > 200) history.removeAt(0)
        currentDir = dir
        virtualTitle = null
        load(true)
    }

    fun up() {
        val parent = currentDir.parentFile ?: return
        virtualTitle = null
        navigate(parent)
    }

    fun back(): Boolean {
        if (virtualTitle != null) {
            virtualTitle = null
            load(true)
            return true
        }
        if (history.isEmpty()) return false
        rememberScroll()
        currentDir = history.removeAt(history.size - 1)
        load(true)
        return true
    }

    private fun rememberScroll() {
        if (virtualTitle == null) scrollMemory[currentDir.path] = lm.findFirstVisibleItemPosition()
    }

    fun refresh() {
        if (virtualTitle != null) {
            val t = ++token
            val files = adapter.items.map { it.file }
            act.io.execute {
                val e = files.filter { it.exists() }.map { Entry(it) }
                act.main.post { if (t == token) adapter.submit(e, true) }
            }
            return
        }
        load(false)
    }

    fun load(restoreScroll: Boolean) {
        val t = ++token
        val dir = currentDir
        val hidden = act.prefs.showHidden
        val cmp = comparator()
        loading.visibility = View.VISIBLE
        updateCrumbs()
        act.io.execute {
            val entries = dir.listFiles()
                ?.filter { hidden || !it.name.startsWith(".") }
                ?.map { Entry(it) }
                ?.sortedWith(cmp)
            val space = runCatching { StatFs(dir.path).let { it.availableBytes to it.totalBytes } }.getOrNull()
            act.main.post {
                if (t != token) return@post
                loading.visibility = View.GONE
                adapter.submit(entries ?: emptyList(), false)
                empty.visibility = if (entries.isNullOrEmpty()) View.VISIBLE else View.GONE
                empty.text = if (entries == null) "Složku nejde přečíst" else "Prázdná složka"
                status.text = buildString {
                    append(Fmt.items(entries?.size ?: 0))
                    if (space != null) append(" · volno ${Fmt.size(space.first)} z ${Fmt.size(space.second)}")
                }
                if (restoreScroll) lm.scrollToPositionWithOffset(scrollMemory[dir.path] ?: 0, 0)
            }
        }
    }

    fun showVirtual(title: String, files: List<File>) {
        rememberScroll()
        val t = ++token
        virtualTitle = title
        loading.visibility = View.GONE
        updateCrumbs()
        act.io.execute {
            val e = files.map { Entry(it) }
            act.main.post {
                if (t != token) return@post
                adapter.submit(e, true)
                empty.visibility = if (e.isEmpty()) View.VISIBLE else View.GONE
                empty.text = "Nic nenalezeno"
                status.text = "${Fmt.items(e.size)} · zpět = návrat do složky"
                lm.scrollToPosition(0)
            }
        }
    }

    private fun comparator(): Comparator<Entry> {
        val collator = Collator.getInstance(Locale("cs")).apply { strength = Collator.SECONDARY }
        val byName = Comparator<Entry> { a, b -> collator.compare(a.name, b.name) }
        var c: Comparator<Entry> = when (act.prefs.sortMode) {
            1 -> compareBy<Entry> { it.size }.then(byName)
            2 -> compareBy<Entry> { it.modified }.then(byName)
            3 -> compareBy<Entry> { FileTypes.ext(it.name) }.then(byName)
            else -> byName
        }
        if (act.prefs.sortDesc) c = c.reversed()
        return compareBy<Entry> { !it.isDir }.then(c)
    }

    private fun updateCrumbs() {
        crumbs.removeAllViews()
        val vt = virtualTitle
        if (vt != null) {
            crumbs.addView(crumb(vt, null, true))
            return
        }
        val internal = act.internalRoot.path
        val path = currentDir.path
        val parts = ArrayList<Pair<String, File>>()
        var acc: String
        val rest: String
        if (path == internal || path.startsWith("$internal/")) {
            parts.add("Interní" to File(internal))
            acc = internal
            rest = path.removePrefix(internal)
        } else {
            parts.add("/" to File("/"))
            acc = ""
            rest = path
        }
        rest.split('/').filter { it.isNotEmpty() }.forEach {
            acc += "/$it"
            parts.add(it to File(acc))
        }
        parts.forEachIndexed { i, (name, f) ->
            if (i > 0) crumbs.addView(TextView(act).apply { text = "›"; alpha = 0.5f })
            crumbs.addView(crumb(name, f, i == parts.lastIndex))
        }
        crumbs.doOnNextLayout { crumbScroll.scrollTo(it.width, 0) }
    }

    private fun crumb(label: String, target: File?, last: Boolean): TextView = TextView(act).apply {
        text = label
        val pad = act.dp(8)
        setPadding(pad, pad, pad, pad)
        textSize = 14f
        setTypeface(typeface, if (last) Typeface.BOLD else Typeface.NORMAL)
        if (target != null) {
            val tv = TypedValue()
            act.theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
            setBackgroundResource(tv.resourceId)
            setOnClickListener {
                act.setActive(this@FilePane)
                navigate(target)
            }
        }
    }

    override fun onItemClick(pos: Int) {
        act.setActive(this)
        val e = adapter.items.getOrNull(pos) ?: return
        if (adapter.selected.isNotEmpty()) {
            onItemSelectToggle(pos)
            return
        }
        if (e.isDir) navigate(e.file) else act.openFile(e.file)
    }

    override fun onItemSelectToggle(pos: Int) {
        act.setActive(this)
        adapter.toggle(pos)
        act.onSelectionChanged(this)
    }
}
