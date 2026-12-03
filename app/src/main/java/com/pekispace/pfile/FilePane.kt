package com.pekispace.pfile

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.os.StatFs
import android.util.TypedValue
import android.view.DragEvent
import android.view.MotionEvent
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.doOnNextLayout
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.color.MaterialColors
import java.io.File
import java.text.Collator
import java.util.Locale

/** Jeden panel se seznamem. Umí složku, výsledky hledání/analýzy, koš a obsah archivu. */
class FilePane(private val act: MainActivity, val root: View) : FileAdapter.Listener {

    enum class Mode { DIR, SEARCH, ANALYSIS, TRASH, ARCHIVE }

    private val header: View = root.findViewById(R.id.paneHeader)
    private val upBtn: ImageButton = root.findViewById(R.id.upBtn)
    private val crumbs: LinearLayout = root.findViewById(R.id.crumbs)
    private val crumbScroll: HorizontalScrollView = root.findViewById(R.id.crumbScroll)
    private val status: TextView = root.findViewById(R.id.status)
    private val list: RecyclerView = root.findViewById(R.id.list)
    private val empty: TextView = root.findViewById(R.id.empty)
    private val loading: ProgressBar = root.findViewById(R.id.loading)
    private var lm: LinearLayoutManager = LinearLayoutManager(act)

    val adapter = FileAdapter(this)

    /** Složka panelu; v archivu je to složka, kde archiv leží. */
    var currentDir: File = File("/")
        private set
    var mode = Mode.DIR
        private set
    var archive: Archive? = null
        private set

    private var title: String? = null
    private var source: List<Entry> = emptyList()
    private var sourcePaths = false
    private var emptyText = ""
    private var filter = ""
    private var arcDir = ""
    private val history = ArrayList<File>()
    private val scrollMemory = HashMap<String, Int>()
    private var token = 0
    private var isActive = false

    init {
        list.layoutManager = lm
        list.adapter = adapter
        list.addOnItemTouchListener(object : RecyclerView.SimpleOnItemTouchListener() {
            override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
                if (e.actionMasked == MotionEvent.ACTION_DOWN) act.setActive(this@FilePane)
                return false
            }
        })
        list.setOnDragListener { _, ev -> onDrag(ev) }
        // drobečková cesta se posouvá vodorovně – ať ji nepřebije přejíždění obrazovek
        crumbScroll.setOnTouchListener { v, e ->
            if (e.actionMasked == MotionEvent.ACTION_DOWN &&
                (crumbScroll.canScrollHorizontally(1) || crumbScroll.canScrollHorizontally(-1))
            ) v.parent?.requestDisallowInterceptTouchEvent(true)
            false
        }
        applyViewMode()
        header.setOnClickListener { act.setActive(this) }
        upBtn.setOnClickListener {
            act.setActive(this)
            up()
        }
    }

    fun setStart(dir: File) {
        currentDir = dir
    }

    /** Aktivní panel má modrou lištu s bílým textem. */
    fun setActive(active: Boolean) {
        isActive = active
        header.setBackgroundColor(if (active) ContextCompat.getColor(act, R.color.pane_active) else Color.TRANSPARENT)
        val fg = headerText()
        upBtn.imageTintList = ColorStateList.valueOf(fg)
        for (i in 0 until crumbs.childCount) (crumbs.getChildAt(i) as? TextView)?.setTextColor(fg)
    }

    private fun headerText(): Int =
        if (isActive) ContextCompat.getColor(act, R.color.on_pane_active)
        else MaterialColors.getColor(header, com.google.android.material.R.attr.colorOnSurface)

    /** Seznam / mřížka; počet sloupců podle šířky panelu. */
    fun applyViewMode() {
        val grid = act.prefs.grid
        val cur = lm
        if (grid) {
            val w = if (list.width > 0) list.width else act.resources.displayMetrics.widthPixels
            val span = (w / act.dp(96)).coerceAtLeast(2)
            if (cur is GridLayoutManager) {
                if (cur.spanCount != span) cur.spanCount = span
            } else {
                val first = cur.findFirstVisibleItemPosition()
                lm = GridLayoutManager(act, span)
                list.layoutManager = lm
                if (first > 0) lm.scrollToPosition(first)
            }
        } else if (cur is GridLayoutManager) {
            val first = cur.findFirstVisibleItemPosition()
            lm = LinearLayoutManager(act)
            list.layoutManager = lm
            if (first > 0) lm.scrollToPosition(first)
        }
        adapter.grid = grid
    }

    // ---------- filtr ----------

    /** Zobrazí seznam (přes aktuální filtr). */
    private fun present(entries: List<Entry>, paths: Boolean, emptyMsg: String) {
        source = entries
        sourcePaths = paths
        emptyText = emptyMsg
        applyFilter()
    }

    fun setFilter(q: String) {
        val f = q.trim()
        if (f == filter) return
        filter = f
        applyFilter()
    }

    private fun applyFilter() {
        val list = if (filter.isEmpty()) source else source.filter { it.name.contains(filter, ignoreCase = true) }
        adapter.submit(list, sourcePaths)
        empty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        empty.text = if (filter.isNotEmpty() && source.isNotEmpty()) "Nic neodpovídá filtru" else emptyText
    }

    /** Při přechodu jinam se filtr ruší. */
    private fun resetFilter() {
        if (filter.isEmpty()) return
        filter = ""
        act.onPaneFilterReset(this)
    }

    fun updateArchive(a: Archive) {
        if (mode == Mode.ARCHIVE) archive = a
    }

    // ---------- navigace ----------

    private fun setDirMode() {
        mode = Mode.DIR
        title = null
        archive = null
        arcDir = ""
    }

    fun navigate(dir: File) {
        if (mode == Mode.DIR && dir.path == currentDir.path) {
            refresh()
            return
        }
        rememberScroll()
        history.add(currentDir)
        if (history.size > 200) history.removeAt(0)
        currentDir = dir
        setDirMode()
        load(true)
    }

    fun up() {
        when (mode) {
            Mode.DIR -> currentDir.parentFile?.let { navigate(it) }
            Mode.ARCHIVE -> if (arcDir.isNotEmpty()) {
                arcDir = arcDir.substringBeforeLast('/', "")
                showArchiveDir(false)
            } else {
                leaveSpecial()
            }
            else -> leaveSpecial()
        }
    }

    fun back(): Boolean {
        if (mode != Mode.DIR) {
            up()
            return true
        }
        if (history.isEmpty()) {
            // bez historie (třeba po startu v zapamatované složce) jde zpět o patro výš, až po kořen úložiště
            val parent = currentDir.parentFile ?: return false
            if (Storage.roots(act).any { it.path == currentDir.path }) return false
            rememberScroll()
            currentDir = parent
            load(true)
            return true
        }
        rememberScroll()
        currentDir = history.removeAt(history.size - 1)
        load(true)
        return true
    }

    private fun leaveSpecial() {
        setDirMode()
        load(true)
    }

    private fun rememberScroll() {
        if (mode == Mode.DIR) scrollMemory[currentDir.path] = lm.findFirstVisibleItemPosition()
    }

    fun refresh() {
        when (mode) {
            Mode.DIR -> load(false)
            Mode.ARCHIVE -> showArchiveDir(true)
            else -> {
                val t = ++token
                val items = source
                act.io.execute {
                    val e = items.filter { it.file?.exists() == true }
                    act.main.post {
                        if (t != token) return@post
                        present(e, true, emptyText)
                    }
                }
            }
        }
    }

    // ---------- obsah ----------

    fun load(restoreScroll: Boolean) {
        val t = ++token
        val dir = currentDir
        val hidden = act.prefs.showHidden
        val cmp = comparator()
        if (restoreScroll) resetFilter()
        loading.visibility = View.VISIBLE
        updateCrumbs()
        act.io.execute {
            val entries = dir.listFiles()
                ?.filter { (hidden || !it.name.startsWith(".")) && act.acceptFile(it) }
                ?.map { Entry.of(it) }
                ?.sortedWith(cmp)
            val space = runCatching { StatFs(dir.path).let { it.availableBytes to it.totalBytes } }.getOrNull()
            act.main.post {
                if (t != token) return@post
                loading.visibility = View.GONE
                present(entries ?: emptyList(), false, if (entries == null) "Složku nejde přečíst" else "Prázdná složka")
                status.text = buildString {
                    append(Fmt.items(entries?.size ?: 0))
                    if (space != null) append(" · volno ${Fmt.size(space.first)} z ${Fmt.size(space.second)}")
                }
                if (restoreScroll) lm.scrollToPositionWithOffset(scrollMemory[dir.path] ?: 0, 0)
            }
        }
    }

    /** Hledání, analýza, koš – seznam připravený předem. */
    fun showVirtual(m: Mode, t: String, entries: List<Entry>, statusText: String) {
        rememberScroll()
        resetFilter()
        token++
        mode = m
        title = t
        archive = null
        arcDir = ""
        loading.visibility = View.GONE
        updateCrumbs()
        present(entries, true, if (m == Mode.TRASH) "Koš je prázdný" else "Nic nenalezeno")
        status.text = statusText
        lm.scrollToPosition(0)
    }

    fun showArchive(f: File, arc: Archive) {
        rememberScroll()
        val parent = f.parentFile
        if (parent != null && parent.path != currentDir.path) {
            if (mode == Mode.DIR) history.add(currentDir)
            currentDir = parent
        }
        mode = Mode.ARCHIVE
        title = null
        archive = arc
        arcDir = ""
        showArchiveDir(false)
    }

    private fun showArchiveDir(keepScroll: Boolean) {
        val arc = archive ?: return
        if (!keepScroll) resetFilter()
        token++
        loading.visibility = View.GONE
        val entries = arc.list(arcDir).map { Entry.of(it) }.sortedWith(comparator())
        present(entries, false, "Prázdné")
        status.text = "${Fmt.items(entries.size)} · archiv, souborů celkem ${arc.count}"
        updateCrumbs()
        if (!keepScroll) lm.scrollToPosition(0)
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

    // ---------- drobečková navigace ----------

    private fun updateCrumbs() {
        crumbs.removeAllViews()
        when (mode) {
            Mode.DIR -> dirCrumbs()
            Mode.ARCHIVE -> {
                val parts = ArrayList<Pair<String, String>>()
                parts.add((archive?.file?.name ?: "archiv") to "")
                var acc = ""
                arcDir.split('/').filter { it.isNotEmpty() }.forEach {
                    acc = if (acc.isEmpty()) it else "$acc/$it"
                    parts.add(it to acc)
                }
                parts.forEachIndexed { i, (label, d) ->
                    if (i > 0) addSep()
                    crumbs.addView(crumb(label, i == parts.lastIndex) {
                        arcDir = d
                        showArchiveDir(false)
                    })
                }
            }
            else -> crumbs.addView(crumb(title ?: "", true, null))
        }
        crumbs.doOnNextLayout { crumbScroll.scrollTo(it.width, 0) }
        act.updateTrashAction()
    }

    private fun dirCrumbs() {
        val internal = Storage.internal.path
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
            if (i > 0) addSep()
            crumbs.addView(crumb(name, i == parts.lastIndex) { navigate(f) })
        }
    }

    private fun addSep() {
        crumbs.addView(TextView(act).apply {
            text = "›"
            alpha = 0.6f
            setTextColor(headerText())
        })
    }

    private fun crumb(label: String, last: Boolean, onClick: (() -> Unit)?): TextView = TextView(act).apply {
        text = label
        val pad = act.dp(8)
        setPadding(pad, pad, pad, pad)
        textSize = 14f
        setTextColor(headerText())
        setTypeface(typeface, if (last) Typeface.BOLD else Typeface.NORMAL)
        if (onClick != null) {
            val tv = TypedValue()
            act.theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
            setBackgroundResource(tv.resourceId)
            setOnClickListener {
                act.setActive(this@FilePane)
                onClick()
            }
        }
    }

    // ---------- klepnutí ----------

    override fun onItemClick(pos: Int) {
        act.setActive(this)
        val e = adapter.items.getOrNull(pos) ?: return
        if (adapter.selected.isNotEmpty() || mode == Mode.TRASH) {
            onItemSelectToggle(pos)
            return
        }
        val a = e.arc
        if (a != null) {
            if (a.isDir) {
                arcDir = a.path
                showArchiveDir(false)
            } else {
                act.viewArchiveEntry(this, a)
            }
            return
        }
        val f = e.file ?: return
        if (e.isDir) navigate(f) else act.openFile(f, this)
    }

    override fun onItemSelectToggle(pos: Int) {
        act.setActive(this)
        adapter.toggle(pos)
        act.onSelectionChanged(this)
    }

    override fun onItemLongPress(pos: Int) {
        act.setActive(this)
        val e = adapter.items.getOrNull(pos) ?: return
        if (e.key in adapter.selected) return
        // už je něco označené → dlouhý stisk označí všechno mezi tím
        if (adapter.selected.isEmpty()) adapter.toggle(pos) else adapter.selectRangeTo(pos)
        act.onSelectionChanged(this)
    }

    // ---------- přetahování ----------

    override fun onItemDragStart(pos: Int, view: View) {
        if (mode == Mode.TRASH) return
        val entries = adapter.selectedEntries().ifEmpty { listOfNotNull(adapter.items.getOrNull(pos)) }
        if (entries.isNotEmpty()) act.startDrag(this, entries, view)
    }

    /** Složka pod prstem, do které jde pustit (ne přetahovaná položka sama). */
    private fun folderAt(x: Float, y: Float, payload: MainActivity.DragPayload): Entry? {
        if (mode == Mode.ARCHIVE || mode == Mode.TRASH) return null
        val child = list.findChildViewUnder(x, y) ?: return null
        val e = adapter.items.getOrNull(list.getChildAdapterPosition(child)) ?: return null
        if (!e.isDir || e.file == null) return null
        if (payload.entries.any { it.key == e.key }) return null
        return e
    }

    private fun highlight(on: Boolean) {
        if (on) header.setBackgroundColor(ContextCompat.getColor(act, R.color.pane_drop))
        else setActive(act.active === this)
    }

    private fun onDrag(ev: DragEvent): Boolean {
        val payload = ev.localState as? MainActivity.DragPayload ?: return false
        when (ev.action) {
            DragEvent.ACTION_DRAG_STARTED -> return true
            DragEvent.ACTION_DRAG_ENTERED -> highlight(true)
            DragEvent.ACTION_DRAG_LOCATION -> {
                val edge = act.dp(56)
                when {
                    ev.y < edge -> list.scrollBy(0, -act.dp(16))
                    ev.y > list.height - edge -> list.scrollBy(0, act.dp(16))
                }
                adapter.dropKey = folderAt(ev.x, ev.y, payload)?.key
                act.onDragEdge(ev.x, list.width)
            }
            DragEvent.ACTION_DRAG_EXITED, DragEvent.ACTION_DRAG_ENDED -> {
                highlight(false)
                adapter.dropKey = null
            }
            DragEvent.ACTION_DROP -> {
                val target = folderAt(ev.x, ev.y, payload)?.file
                    ?: if (mode == Mode.DIR) currentDir else null
                highlight(false)
                adapter.dropKey = null
                if (target == null) act.toast("Sem pustit nejde") else act.onDrop(payload, target)
            }
        }
        return true
    }
}
