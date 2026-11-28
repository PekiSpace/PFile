package com.pekispace.pekifile

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.DialogInterface
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.view.ActionMode
import androidx.appcompat.widget.PopupMenu
import androidx.appcompat.widget.SearchView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.core.view.GravityCompat
import androidx.core.widget.doAfterTextChanged
import androidx.drawerlayout.widget.DrawerLayout
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.navigation.NavigationView
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    lateinit var prefs: Prefs
    val io: ExecutorService = Executors.newSingleThreadExecutor()
    private val bg: ExecutorService = Executors.newCachedThreadPool()
    val main = Handler(Looper.getMainLooper())

    private lateinit var drawer: DrawerLayout
    private lateinit var nav: NavigationView
    private lateinit var panesBox: LinearLayout
    private lateinit var divider: View
    private lateinit var pager: ViewPager2
    private var pagerOn = false
    private var lastEdgeFlip = 0L
    private lateinit var pasteBar: View
    private lateinit var pasteText: TextView
    private lateinit var panes: Array<FilePane>
    lateinit var active: FilePane
        private set

    private var actionMode: ActionMode? = null
    private var selectionPane: FilePane? = null
    private var clip: List<File> = emptyList()
    private var clipCut = false
    private var loaded = false
    private var permDialog: AlertDialog? = null
    private val navTargets = HashMap<Int, File>()
    private var filterItem: MenuItem? = null

    /** Spuštěno jinou aplikací kvůli výběru souboru. */
    private var pickMode = false
    private var pickMime = "*/*"
    private var pickMultiple = false

    fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        setContentView(R.layout.activity_main)

        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        drawer = findViewById(R.id.drawer)
        nav = findViewById(R.id.nav)
        toolbar.setNavigationIcon(R.drawable.ic_menu)
        toolbar.setNavigationContentDescription("Menu")
        toolbar.setNavigationOnClickListener {
            buildDrawer()
            drawer.openDrawer(GravityCompat.START)
        }

        panesBox = findViewById(R.id.panes)
        divider = findViewById(R.id.paneDivider)
        pager = findViewById(R.id.pager)
        pager.offscreenPageLimit = 1
        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                if (pagerOn) setActive(panes[position])
            }
        })
        pasteBar = findViewById(R.id.pasteBar)
        pasteText = findViewById(R.id.pasteText)

        val action = intent?.action
        if (action == Intent.ACTION_GET_CONTENT || action == Intent.ACTION_PICK) {
            pickMode = true
            pickMime = intent.type ?: "*/*"
            pickMultiple = intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false)
            supportActionBar?.title = if (pickMultiple) "Vyber soubory" else "Vyber soubor"
        }
        val shortcutDir = shortcutDir(intent)

        panes = arrayOf(FilePane(this, findViewById(R.id.pane1)), FilePane(this, findViewById(R.id.pane2)))
        panes[0].setStart(shortcutDir ?: startDir(prefs.lastPath1, true))
        panes[1].setStart(startDir(prefs.lastPath2, false))
        active = panes[0]
        applyLayout()

        findViewById<FloatingActionButton>(R.id.fab).setOnClickListener { showCreateMenu(it) }
        findViewById<View>(R.id.pasteCancel).setOnClickListener { setClip(emptyList(), false) }
        findViewById<View>(R.id.pasteHere).setOnClickListener { paste() }

        bg.execute {
            runCatching { FileOps.deleteRec(File(cacheDir, "arc"), null) }
            runCatching { Trash.purgeOlderThan(Storage.roots(this), TRASH_DAYS * 24L * 3600 * 1000) }
        }
        if (savedInstanceState == null && CrashLog.consumeCrashFlag(this)) {
            MaterialAlertDialogBuilder(this)
                .setTitle("PFile minule spadl")
                .setMessage("Záznam pádu je uložený v Nastavení → Záznamy chyb. Můžeš ho rovnou nasdílet.")
                .setPositiveButton("Ukázat") { _, _ -> showLogs() }
                .setNegativeButton("Zavřít", null)
                .show()
        }

        buildDrawer()
        nav.setNavigationItemSelectedListener {
            drawer.closeDrawer(GravityCompat.START)
            onNavItem(it)
            true
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    drawer.isDrawerOpen(GravityCompat.START) -> drawer.closeDrawer(GravityCompat.START)
                    active.back() -> Unit
                    else -> finish()
                }
            }
        })
    }

    /** first = první panel; u „pevné složky“ se týká jen jeho. */
    private fun startDir(last: String?, first: Boolean): File {
        fun dir(path: String?) = path?.let { File(it) }?.takeIf { it.isDirectory }
        return when (prefs.startMode) {
            1 -> Storage.internal
            2 -> (if (first) dir(prefs.startPath) else dir(last)) ?: Storage.internal
            else -> dir(last) ?: Storage.internal
        }
    }

    private fun shortcutDir(i: Intent?): File? =
        i?.takeIf { it.action == ACTION_OPEN_DIR }
            ?.getStringExtra(EXTRA_DIR)
            ?.let { File(it) }
            ?.takeIf { it.isDirectory }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        shortcutDir(intent)?.let { active.navigate(it) }
    }

    override fun onResume() {
        super.onResume()
        if (hasAccess()) {
            permDialog?.dismiss()
            if (!loaded) {
                loaded = true
                panes.forEach { it.load(true) }
            } else {
                refreshAll()
            }
        } else {
            askAccess()
        }
    }

    override fun onPause() {
        super.onPause()
        if (pickMode) return
        prefs.lastPath1 = panes[0].currentDir.path
        prefs.lastPath2 = panes[1].currentDir.path
    }

    override fun onDestroy() {
        super.onDestroy()
        io.shutdown()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyLayout()
    }

    // ---------- panely ----------

    /** Obě obrazovky jako stránky, mezi kterými se přejíždí prstem. */
    private inner class PaneAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = 2
        override fun getItemViewType(position: Int) = position

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val v = panes[viewType].root
            (v.parent as? ViewGroup)?.removeView(v)
            v.layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            v.visibility = View.VISIBLE
            return object : RecyclerView.ViewHolder(v) {}
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {}
    }

    private fun applyLayout() {
        val mode = prefs.layoutMode
        val land = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val idx = panes.indexOf(active)
        if (mode == 0 && !land) {
            if (!pagerOn) {
                pagerOn = true
                panesBox.visibility = View.GONE
                panes.forEach { (it.root.parent as? ViewGroup)?.removeView(it.root) }
                pager.visibility = View.VISIBLE
                pager.adapter = PaneAdapter()
                pager.setCurrentItem(idx, false)
            } else if (pager.currentItem != idx) {
                pager.setCurrentItem(idx, true)
            }
            panes.forEach { it.setActive(it === active) }
            supportActionBar?.subtitle = if (idx == 0) "● ○" else "○ ●"
            for (p in panes) p.root.post { p.applyViewMode() }
            return
        }
        if (pagerOn) {
            pagerOn = false
            pager.adapter = null
            pager.visibility = View.GONE
            panes.forEach { (it.root.parent as? ViewGroup)?.removeView(it.root) }
            (divider.parent as? ViewGroup)?.removeView(divider)
            panesBox.removeAllViews()
            panesBox.addView(panes[0].root)
            panesBox.addView(divider)
            panesBox.addView(panes[1].root)
            panesBox.visibility = View.VISIBLE
        }
        supportActionBar?.subtitle = null
        val dual = mode != 3
        val horizontal = land || mode == 1
        panesBox.orientation = if (horizontal) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        val mp = ViewGroup.LayoutParams.MATCH_PARENT
        for (p in panes) {
            p.root.layoutParams = LinearLayout.LayoutParams(if (horizontal) 0 else mp, if (horizontal) mp else 0, 1f)
            p.root.visibility = if (dual || p === active) View.VISIBLE else View.GONE
            p.setActive(p === active)
        }
        divider.layoutParams = LinearLayout.LayoutParams(if (horizontal) dp(1) else mp, if (horizontal) mp else dp(1))
        divider.visibility = if (dual) View.VISIBLE else View.GONE
        for (p in panes) p.root.post { p.applyViewMode() }
    }

    /** Při tažení k okraji obrazovky přepne na druhou obrazovku. */
    fun onDragEdge(x: Float, width: Int) {
        if (!pagerOn) return
        val now = SystemClock.uptimeMillis()
        if (now - lastEdgeFlip < 800) return
        val edge = dp(36)
        val cur = pager.currentItem
        val target = when {
            x < edge && cur == 1 -> 0
            x > width - edge && cur == 0 -> 1
            else -> return
        }
        lastEdgeFlip = now
        pager.setCurrentItem(target, true)
    }

    fun setActive(p: FilePane) {
        if (active === p) return
        filterItem?.collapseActionView()
        active = p
        applyLayout()
    }

    private fun other(p: FilePane) = if (p === panes[0]) panes[1] else panes[0]

    private fun refreshAll() = panes.forEach { it.refresh() }

    // ---------- menu ----------

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_main, menu)
        filterItem = menu.findItem(R.id.action_filter)
        (filterItem?.actionView as? SearchView)?.apply {
            queryHint = "Filtr v této složce"
            setOnQueryTextListener(object : SearchView.OnQueryTextListener {
                override fun onQueryTextSubmit(query: String?): Boolean {
                    clearFocus()
                    return true
                }

                override fun onQueryTextChange(newText: String?): Boolean {
                    active.setFilter(newText ?: "")
                    return true
                }
            })
        }
        return true
    }

    /** Panel změnil složku – filtr v liště pryč. */
    fun onPaneFilterReset(p: FilePane) {
        if (p === active) filterItem?.collapseActionView()
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        menu.findItem(
            when (prefs.layoutMode) {
                1 -> R.id.lay_side
                2 -> R.id.lay_stack
                3 -> R.id.lay_single
                else -> R.id.lay_pager
            }
        ).isChecked = true
        menu.findItem(R.id.action_hidden).isChecked = prefs.showHidden
        menu.findItem(R.id.action_grid).isChecked = prefs.grid
        menu.findItem(R.id.sort_desc).isChecked = prefs.sortDesc
        menu.findItem(
            when (prefs.sortMode) {
                1 -> R.id.sort_size
                2 -> R.id.sort_date
                3 -> R.id.sort_type
                else -> R.id.sort_name
            }
        ).isChecked = true
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_search -> showSearch()
            R.id.action_switch -> setActive(other(active))
            R.id.lay_pager -> setLayoutMode(0)
            R.id.lay_side -> setLayoutMode(1)
            R.id.lay_stack -> setLayoutMode(2)
            R.id.lay_single -> setLayoutMode(3)
            R.id.action_layout -> return true
            R.id.sort_name -> setSort(0)
            R.id.sort_size -> setSort(1)
            R.id.sort_date -> setSort(2)
            R.id.sort_type -> setSort(3)
            R.id.sort_desc -> {
                prefs.sortDesc = !prefs.sortDesc
                refreshAll()
            }
            R.id.action_grid -> {
                prefs.grid = !prefs.grid
                panes.forEach { it.applyViewMode() }
            }
            R.id.action_hidden -> {
                prefs.showHidden = !prefs.showHidden
                refreshAll()
            }
            R.id.action_refresh -> active.refresh()
            R.id.action_bookmark -> addBookmark(active.currentDir)
            R.id.action_largest -> findLargest()
            R.id.action_analyze -> analyze()
            R.id.action_trash -> showTrash()
            R.id.action_about -> about()
            R.id.action_settings -> settings()
            R.id.action_compare -> comparePanes()
            R.id.action_shortcut -> pinShortcut(active.currentDir)
            R.id.action_sort -> return true
            else -> return super.onOptionsItemSelected(item)
        }
        invalidateOptionsMenu()
        return true
    }

    private fun setLayoutMode(mode: Int) {
        prefs.layoutMode = mode
        applyLayout()
    }

    private fun setSort(mode: Int) {
        prefs.sortMode = mode
        refreshAll()
    }

    // ---------- oprávnění ----------

    private fun hasAccess(): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED

    private fun askAccess() {
        if (permDialog?.isShowing == true) return
        permDialog = MaterialAlertDialogBuilder(this)
            .setTitle("Přístup k souborům")
            .setMessage("PFile potřebuje přístup ke všem souborům. Nic nikam neposílá – nemá ani oprávnění k internetu.")
            .setCancelable(false)
            .setPositiveButton("Povolit") { _, _ -> requestAccess() }
            .setNegativeButton("Zavřít") { _, _ -> finish() }
            .show()
    }

    private fun requestAccess() {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                startActivity(
                    Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))
                )
            } catch (e: ActivityNotFoundException) {
                startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        } else {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE),
                1
            )
        }
    }

    // ---------- výběr ----------

    fun onSelectionChanged(p: FilePane) {
        selectionPane?.let { if (it !== p) it.adapter.clearSelection() }
        selectionPane = p
        val n = p.adapter.selected.size
        if (n == 0) {
            actionMode?.finish()
            return
        }
        if (actionMode == null) actionMode = startSupportActionMode(modeCallback)
        actionMode?.title = "Vybráno: $n"
        actionMode?.invalidate()
    }

    private val modeCallback = object : ActionMode.Callback {
        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
            mode.menuInflater.inflate(R.menu.menu_selection, menu)
            return true
        }

        override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
            val pane = selectionPane ?: return false
            val entries = pane.adapter.selectedEntries()
            val files = entries.mapNotNull { it.file }
            val inArchive = pane.mode == FilePane.Mode.ARCHIVE
            val inTrash = pane.mode == FilePane.Mode.TRASH
            val normal = !inArchive && !inTrash
            val one = files.size == 1
            val f = files.firstOrNull()
            val allFiles = files.isNotEmpty() && files.all { it.isFile }
            fun show(id: Int, v: Boolean) {
                menu.findItem(id).isVisible = v
            }
            show(R.id.sel_copy, normal)
            show(R.id.sel_cut, normal)
            show(R.id.sel_delete, normal)
            show(R.id.sel_rename, normal && one)
            show(R.id.sel_batch_rename, normal && files.size > 1)
            show(R.id.sel_copy_other, normal)
            show(R.id.sel_move_other, normal)
            show(R.id.sel_share, normal && allFiles)
            show(R.id.sel_open_with, normal && one && allFiles)
            show(R.id.sel_open_text, normal && one && allFiles)
            show(R.id.sel_zip, normal)
            show(R.id.sel_extract, normal && one && f != null && (Archive.typeOf(f) != null || f.name.endsWith(".gz", true)))
            show(R.id.sel_browse, normal && one && f != null && Archive.typeOf(f) != null)
            show(R.id.sel_encrypt, normal && allFiles && files.none { it.name.endsWith(Crypto.EXT) })
            show(R.id.sel_decrypt, normal && files.isNotEmpty() && files.all { it.name.endsWith(Crypto.EXT) })
            show(R.id.sel_bookmark, normal && one && f?.isDirectory == true)
            show(R.id.sel_props, normal)
            show(R.id.arc_extract_here, inArchive)
            show(R.id.arc_extract_other, inArchive)
            show(R.id.trash_restore, inTrash)
            show(R.id.trash_purge, inTrash)
            show(R.id.sel_range, entries.size >= 2)
            show(R.id.sel_shortcut, normal && one && f?.isDirectory == true)
            show(R.id.pick_done, pickMode && pickMultiple && allFiles)
            return true
        }

        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
            val pane = selectionPane ?: return false
            if (item.itemId == R.id.sel_all || item.itemId == R.id.sel_range) {
                if (item.itemId == R.id.sel_all) pane.adapter.selectAll() else pane.adapter.selectRange()
                onSelectionChanged(pane)
                return true
            }
            val entries = pane.adapter.selectedEntries()
            mode.finish()
            doAction(item.itemId, pane, entries)
            return true
        }

        override fun onDestroyActionMode(mode: ActionMode) {
            actionMode = null
            selectionPane?.adapter?.clearSelection()
            selectionPane = null
        }
    }

    private fun doAction(id: Int, pane: FilePane, entries: List<Entry>) {
        if (entries.isEmpty()) return
        val files = entries.mapNotNull { it.file }
        when (id) {
            R.id.arc_extract_here -> extractFromArchive(pane, entries, pane.currentDir)
            R.id.arc_extract_other -> extractFromArchive(pane, entries, other(pane).currentDir)
            R.id.trash_restore -> runTask("Obnovování", { p -> Trash.restore(files, p) }) { failed ->
                toast(if (failed > 0) "Nepodařilo se obnovit: $failed" else "Obnoveno")
            }
            R.id.trash_purge -> confirmPurge(files)
        }
        if (files.isEmpty()) return
        when (id) {
            R.id.sel_copy -> setClip(files, false)
            R.id.sel_cut -> setClip(files, true)
            R.id.sel_delete -> confirmDelete(files)
            R.id.sel_rename -> rename(files[0])
            R.id.sel_batch_rename -> batchRename(files)
            R.id.sel_share -> share(files)
            R.id.sel_zip -> packDialog(files)
            R.id.sel_shortcut -> pinShortcut(files[0])
            R.id.pick_done -> returnPick(files)
            R.id.sel_extract -> extract(files[0])
            R.id.sel_browse -> browseArchive(pane, files[0])
            R.id.sel_encrypt -> passwordDialog(files, encrypt = true)
            R.id.sel_decrypt -> passwordDialog(files, encrypt = false)
            R.id.sel_copy_other -> transfer(files, other(pane).currentDir, move = false)
            R.id.sel_move_other -> transfer(files, other(pane).currentDir, move = true)
            R.id.sel_open_with -> openExternal(files[0], chooser = true)
            R.id.sel_open_text -> openEditor(files[0])
            R.id.sel_bookmark -> addBookmark(files[0])
            R.id.sel_props -> properties(files)
        }
    }

    // ---------- přetahování ----------

    class DragPayload(val source: FilePane, val entries: List<Entry>)

    /** Stín přetahované položky, při víc položkách s počtem v kolečku. */
    private class CountShadow(v: View, private val count: Int) : View.DragShadowBuilder(v) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val density = v.resources.displayMetrics.density

        override fun onDrawShadow(canvas: Canvas) {
            super.onDrawShadow(canvas)
            if (count < 2) return
            val r = 13f * density
            val cx = canvas.width - r - 4f * density
            val cy = r + 4f * density
            paint.color = 0xFF1E88E5.toInt()
            canvas.drawCircle(cx, cy, r, paint)
            paint.color = Color.WHITE
            paint.textSize = r
            paint.textAlign = Paint.Align.CENTER
            canvas.drawText(count.toString(), cx, cy + r / 3f, paint)
        }
    }

    fun startDrag(pane: FilePane, entries: List<Entry>, v: View) {
        val clip = ClipData.newPlainText("PFile", entries.joinToString("\n") { it.file?.path ?: it.name })
        v.startDragAndDrop(clip, CountShadow(v, entries.size), DragPayload(pane, entries), 0)
    }

    fun onDrop(payload: DragPayload, dest: File) {
        val src = payload.source
        val entries = payload.entries
        actionMode?.finish()
        if (src.mode == FilePane.Mode.ARCHIVE) {
            extractFromArchive(src, entries, dest)
            return
        }
        val files = entries.mapNotNull { it.file }
        if (files.isEmpty() || files.any { it.path == dest.path }) return
        if (files.all { it.parentFile?.path == dest.path }) return
        MaterialAlertDialogBuilder(this)
            .setTitle("${Fmt.items(files.size)} → „${dest.name.ifEmpty { "/" }}“")
            .setItems(arrayOf<CharSequence>("Přesunout", "Kopírovat")) { _, w ->
                transfer(files, dest, move = w == 0)
            }
            .setNegativeButton("Zrušit", null)
            .show()
    }

    // ---------- schránka ----------

    private fun setClip(files: List<File>, cut: Boolean) {
        clip = files
        clipCut = cut
        pasteBar.visibility = if (files.isEmpty()) View.GONE else View.VISIBLE
        pasteText.text = "${if (cut) "Přesunout" else "Kopírovat"}: ${Fmt.items(files.size)}"
    }

    private fun paste() {
        if (active.mode != FilePane.Mode.DIR) {
            toast("Vkládat jde jen do složky")
            return
        }
        val files = clip.filter { it.exists() }
        if (files.isEmpty()) {
            setClip(emptyList(), false)
            return
        }
        val move = clipCut
        transfer(files, active.currentDir, move) { if (move) setClip(emptyList(), false) }
    }

    private fun transfer(files: List<File>, dest: File, move: Boolean, after: (() -> Unit)? = null) {
        runTask(if (move) "Přesouvání" else "Kopírování", { p ->
            val r = uiResolver(p)
            if (move) FileOps.moveAll(files, dest, p, r) else FileOps.copyAll(files, dest, p, r)
        }) { n ->
            toast("${if (move) "Přesunuto" else "Zkopírováno"}: ${Fmt.items(n)}")
            after?.invoke()
        }
    }

    // ---------- úlohy na pozadí ----------

    /**
     * Operace na pozadí s dialogem průběhu. „Na pozadí“ dialog schová, operace běží dál
     * (služba v popředí s oznámením). onError = vlastní ošetření chyby (jinak dialog).
     */
    fun <T> runTask(
        title: String,
        work: (Progress) -> T,
        onError: ((Throwable) -> Unit)? = null,
        onDone: (T) -> Unit
    ) {
        askNotificationsOnce()
        val v = layoutInflater.inflate(R.layout.dialog_progress, null)
        val msg = v.findViewById<TextView>(R.id.progressText)
        val bar = v.findViewById<ProgressBar>(R.id.progressBar)
        val detail = v.findViewById<TextView>(R.id.progressDetail)
        val app = applicationContext
        lateinit var progress: Progress
        progress = Progress(main) { text, done, total ->
            TaskService.progress(app, progress, text, done, total)
            msg.text = text
            if (total > 0) {
                bar.isIndeterminate = false
                bar.max = 1000
                bar.progress = (done * 1000 / total).toInt().coerceIn(0, 1000)
                detail.text = "${Fmt.size(done)} / ${Fmt.size(total)}"
            } else {
                bar.isIndeterminate = true
                detail.text = ""
            }
        }
        val dlg = MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setView(v)
            .setCancelable(false)
            .setNegativeButton("Zrušit", null)
            .setNeutralButton("Na pozadí", null)
            .create()
        dlg.setOnShowListener {
            dlg.getButton(DialogInterface.BUTTON_NEGATIVE).setOnClickListener { b ->
                progress.cancelled = true
                b.isEnabled = false
            }
            dlg.getButton(DialogInterface.BUTTON_NEUTRAL).setOnClickListener { dlg.dismiss() }
        }
        dlg.show()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        TaskService.begin(app, title, progress)
        bg.execute {
            val result = runCatching { work(progress) }
            result.exceptionOrNull()?.let {
                if (it !is CancelledException && it !is PasswordNeededException) CrashLog.log(app, it, "Operace: $title")
            }
            main.post {
                TaskService.end(app, progress)
                if (isDestroyed) {
                    val e = result.exceptionOrNull()
                    Toast.makeText(app, if (e == null) "$title: hotovo" else "$title: ${e.message}", Toast.LENGTH_LONG).show()
                    return@post
                }
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                if (dlg.isShowing) dlg.dismiss()
                refreshAll()
                result.onSuccess { onDone(it) }.onFailure { e ->
                    when {
                        e is CancelledException -> toast("Zrušeno")
                        onError != null -> onError(e)
                        else -> showError(e)
                    }
                }
            }
        }
    }

    private fun askNotificationsOnce() {
        if (Build.VERSION.SDK_INT < 33 || prefs.askedNotifications) return
        prefs.askedNotifications = true
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
        }
    }

    /** Ptá se v UI, pracovní vlákno mezitím čeká. „Pro všechny“ platí do konce operace. */
    private fun uiResolver(p: Progress) = object : ConflictResolver {
        private var all: Resolution? = null

        override fun resolve(target: File, srcIsDir: Boolean): Resolution {
            all?.let { return it }
            val latch = CountDownLatch(1)
            var res = Resolution.KEEP_BOTH
            main.post {
                if (isFinishing || isDestroyed) {
                    latch.countDown()
                    return@post
                }
                val cb = CheckBox(this@MainActivity).apply { text = "Použít pro všechny" }
                val box = FrameLayout(this@MainActivity).apply {
                    setPadding(dp(20), 0, dp(24), 0)
                    addView(cb)
                }
                val labels = if (srcIsDir && target.isDirectory) {
                    arrayOf<CharSequence>("Sloučit složky", "Přeskočit", "Ponechat obojí")
                } else {
                    arrayOf<CharSequence>("Přepsat", "Přeskočit", "Ponechat obojí")
                }
                val values = arrayOf(Resolution.OVERWRITE, Resolution.SKIP, Resolution.KEEP_BOTH)
                MaterialAlertDialogBuilder(this@MainActivity)
                    .setTitle("„${target.name}“ už existuje")
                    .setItems(labels) { _, w ->
                        res = values[w]
                        if (cb.isChecked) all = res
                        latch.countDown()
                    }
                    .setView(box)
                    .setNegativeButton("Zrušit vše") { _, _ ->
                        p.cancelled = true
                        res = Resolution.SKIP
                        latch.countDown()
                    }
                    .setCancelable(false)
                    .show()
            }
            latch.await()
            p.check()
            return res
        }
    }

    private fun showError(e: Throwable) {
        if (isFinishing) return
        MaterialAlertDialogBuilder(this)
            .setTitle("Chyba")
            .setMessage(e.message ?: e.toString())
            .setPositiveButton("OK", null)
            .show()
    }

    fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    // ---------- dialogy ----------

    private fun input(title: String, initial: String, selectBeforeDot: Boolean, hint: String? = null, ok: (String) -> Unit) {
        val et = EditText(this).apply {
            setText(initial)
            setSingleLine()
            this.hint = hint
        }
        val box = FrameLayout(this).apply {
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(et)
        }
        val dlg = MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setView(box)
            .setPositiveButton("OK") { _, _ ->
                val t = et.text.toString().trim()
                if (t.isNotEmpty()) ok(t)
            }
            .setNegativeButton("Zrušit", null)
            .create()
        dlg.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dlg.show()
        et.requestFocus()
        val dot = initial.lastIndexOf('.')
        if (selectBeforeDot && dot > 0) et.setSelection(0, dot) else et.selectAll()
    }

    private fun showCreateMenu(anchor: View) {
        if (active.mode != FilePane.Mode.DIR) {
            toast("Tady nejde nic vytvořit")
            return
        }
        val dir = active.currentDir
        PopupMenu(this, anchor).apply {
            menu.add(0, 1, 0, "Nová složka")
            menu.add(0, 2, 1, "Nový soubor")
            setOnMenuItemClickListener { item ->
                val folder = item.itemId == 1
                input(if (folder) "Nová složka" else "Nový soubor", if (folder) "Nová složka" else "nový.txt", !folder) { name ->
                    val t = File(dir, name)
                    when {
                        !FileOps.validName(name) -> toast("Neplatný název")
                        t.exists() -> toast("Už existuje")
                        else -> {
                            val ok = if (folder) t.mkdirs() else runCatching { t.createNewFile() }.getOrDefault(false)
                            if (ok) refreshAll() else toast("Nepodařilo se vytvořit")
                        }
                    }
                }
                true
            }
            show()
        }
    }

    private fun rename(f: File) {
        input("Přejmenovat", f.name, f.isFile) { name ->
            if (name == f.name) return@input
            if (!FileOps.validName(name)) {
                toast("Neplatný název")
                return@input
            }
            val parent = f.parentFile ?: return@input
            val t = File(parent, name)
            val caseOnly = name.equals(f.name, ignoreCase = true)
            if (t.exists() && !caseOnly) {
                toast("Už existuje")
                return@input
            }
            val ok = if (caseOnly) {
                // na FAT/sdcardfs se jen změna velikosti písmen musí udělat přes dočasné jméno
                val tmp = FileOps.uniqueTarget(parent, ".pekifile_tmp", f.isDirectory)
                f.renameTo(tmp) && tmp.renameTo(t)
            } else f.renameTo(t)
            if (ok) refreshAll() else toast("Přejmenování selhalo")
        }
    }

    private fun batchRename(files: List<File>) {
        val v = layoutInflater.inflate(R.layout.dialog_batch_rename, null)
        val tpl = v.findViewById<EditText>(R.id.brTemplate)
        val start = v.findViewById<EditText>(R.id.brStart)
        val find = v.findViewById<EditText>(R.id.brFind)
        val repl = v.findViewById<EditText>(R.id.brReplace)
        val preview = v.findViewById<TextView>(R.id.brPreview)
        fun plan() = BatchRename.plan(
            files, tpl.text.toString(), find.text.toString(), repl.text.toString(),
            start.text.toString().toIntOrNull() ?: 1
        )
        fun refresh() {
            val pl = plan()
            preview.text = pl.take(8).joinToString("\n") { "${it.first.name} → ${it.second}" } +
                    if (pl.size > 8) "\n… a dalších ${pl.size - 8}" else ""
        }
        listOf(tpl, start, find, repl).forEach { it.doAfterTextChanged { refresh() } }
        refresh()
        MaterialAlertDialogBuilder(this)
            .setTitle("Přejmenovat ${Fmt.items(files.size)}")
            .setView(v)
            .setPositiveButton("Přejmenovat") { _, _ ->
                val pl = plan()
                runTask("Přejmenování", { p -> BatchRename.apply(pl, p) }) { n -> toast("Přejmenováno: ${Fmt.items(n)}") }
            }
            .setNegativeButton("Zrušit", null)
            .show()
    }

    private fun confirmDelete(files: List<File>) {
        val cb = CheckBox(this).apply { text = "Smazat trvale (bez koše)" }
        val box = FrameLayout(this).apply {
            setPadding(dp(20), dp(8), dp(24), 0)
            addView(cb)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Smazat?")
            .setMessage(if (files.size == 1) "„${files[0].name}“" else Fmt.items(files.size))
            .setView(box)
            .setPositiveButton("Smazat") { _, _ ->
                if (cb.isChecked) {
                    runTask("Mazání", { p -> FileOps.deleteAll(files, p) }) { failed ->
                        toast(if (failed > 0) "Nepodařilo se smazat: $failed" else "Smazáno")
                    }
                } else {
                    val roots = Storage.roots(this)
                    runTask("Do koše", { p -> Trash.move(files, roots, p) }) { failed ->
                        toast(if (failed > 0) "Do koše nešlo: $failed – zkus smazat trvale" else "V koši")
                    }
                }
            }
            .setNegativeButton("Zrušit", null)
            .show()
    }

    private fun confirmPurge(files: List<File>) {
        MaterialAlertDialogBuilder(this)
            .setTitle("Smazat trvale?")
            .setMessage(Fmt.items(files.size))
            .setPositiveButton("Smazat") { _, _ ->
                runTask("Mazání", { p -> Trash.purge(files, p) }) { failed ->
                    toast(if (failed > 0) "Nepodařilo se smazat: $failed" else "Smazáno")
                }
            }
            .setNegativeButton("Zrušit", null)
            .show()
    }

    private fun emptyTrash() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Vysypat koš?")
            .setMessage("Všechno v koši se trvale smaže.")
            .setPositiveButton("Vysypat") { _, _ ->
                val roots = Storage.roots(this)
                runTask("Vysypávám koš", { p -> Trash.empty(roots, p) }) { n -> toast("Smazáno: ${Fmt.items(n)}") }
            }
            .setNegativeButton("Zrušit", null)
            .show()
    }

    private fun showTrash() {
        val pane = active
        val roots = Storage.roots(this)
        runTask("Koš", { _ ->
            Trash.list(roots).map {
                val from = File(it.origin).parent ?: "?"
                val what = if (it.file.isDirectory) "složka" else Fmt.size(it.file.length())
                Entry.of(it.file, note = "$what · z $from")
            }
        }) { entries ->
            pane.showVirtual(FilePane.Mode.TRASH, "Koš", entries, "${Fmt.items(entries.size)} · po $TRASH_DAYS dnech se maže samo")
        }
    }

    private fun packDialog(files: List<File>) {
        val dir = files[0].parentFile ?: return
        val first = files[0]
        val base = when {
            files.size > 1 -> dir.name.ifEmpty { "archiv" }
            first.isDirectory -> first.name
            else -> first.name.substringBeforeLast('.').ifEmpty { first.name }
        }
        val v = layoutInflater.inflate(R.layout.dialog_pack, null)
        val name = v.findViewById<EditText>(R.id.packName)
        val group = v.findViewById<RadioGroup>(R.id.packFormat)
        val pass1 = v.findViewById<EditText>(R.id.packPass1)
        val pass2 = v.findViewById<EditText>(R.id.packPass2)
        name.setText(base)
        fun format() = when (group.checkedRadioButtonId) {
            R.id.fmt7z -> Packer.Format.SEVENZ
            R.id.fmtTgz -> Packer.Format.TGZ
            R.id.fmtTar -> Packer.Format.TAR
            else -> Packer.Format.ZIP
        }
        group.setOnCheckedChangeListener { _, _ ->
            val zip = format() == Packer.Format.ZIP
            pass1.isEnabled = zip
            pass2.isEnabled = zip
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Zabalit ${Fmt.items(files.size)}")
            .setView(v)
            .setPositiveButton("Zabalit") { _, _ ->
                val fmt = format()
                val n = name.text.toString().trim().removeSuffix(fmt.ext) + fmt.ext
                val out = File(dir, n)
                val pw = pass1.text.toString().takeIf { fmt == Packer.Format.ZIP && it.isNotEmpty() }
                when {
                    !FileOps.validName(n) -> toast("Neplatný název")
                    out.exists() -> toast("„$n“ už existuje")
                    pw != null && pw != pass2.text.toString() -> toast("Hesla se neshodují")
                    else -> runTask("Balení ${fmt.label}", { p -> Packer.pack(files, out, fmt, pw?.toCharArray(), p) }) {
                        toast("Hotovo: ${out.name}")
                    }
                }
            }
            .setNegativeButton("Zrušit", null)
            .show()
    }

    /** Heslo k archivu; message = proč se ptáme (třeba špatné heslo). */
    private fun askPassword(title: String, message: String, ok: (CharArray) -> Unit) {
        val et = EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            hint = "Heslo"
        }
        val box = FrameLayout(this).apply {
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(et)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setMessage(message)
            .setView(box)
            .setPositiveButton("OK") { _, _ ->
                val pw = et.text.toString()
                if (pw.isNotEmpty()) ok(pw.toCharArray())
            }
            .setNegativeButton("Zrušit", null)
            .show()
        et.requestFocus()
    }

    /** Ošetření chyby u archivu: když chce heslo, zeptá se a zkusí znovu. */
    private fun archiveError(name: String, retry: (CharArray) -> Unit): (Throwable) -> Unit = { e ->
        if (e is PasswordNeededException) askPassword(name, e.message ?: "Archiv je zaheslovaný", retry)
        else showError(e)
    }

    private fun extract(f: File, pw: CharArray? = null) {
        val dest = f.parentFile ?: return
        runTask(
            "Rozbalování",
            { p -> FileOps.extractArchive(f, dest, p, pw) },
            archiveError(f.name) { extract(f, it) }
        ) { target -> toast("Rozbaleno: „${target.name}“") }
    }

    private fun browseArchive(pane: FilePane, f: File, pw: CharArray? = null) {
        runTask(
            "Načítám archiv",
            { p -> Archive.open(f, p, pw) },
            archiveError(f.name) { browseArchive(pane, f, it) }
        ) { arc -> pane.showArchive(f, arc) }
    }

    fun viewArchiveEntry(pane: FilePane, e: ArchiveEntry, arcIn: Archive? = null) {
        val arc = arcIn ?: pane.archive ?: return
        runTask(
            "Otevírám",
            { p -> arc.extractOne(e, cacheDir, p) },
            archiveError(arc.file.name) { pw ->
                val a = arc.withPassword(pw)
                pane.updateArchive(a)
                viewArchiveEntry(pane, e, a)
            }
        ) { f -> openFile(f, null) }
    }

    private fun extractFromArchive(pane: FilePane, entries: List<Entry>, dest: File, arcIn: Archive? = null) {
        val arc = arcIn ?: pane.archive ?: return
        val sel = entries.mapNotNull { it.arc }
        runTask(
            "Rozbalování",
            { p -> arc.extract(sel, dest, p, uiResolver(p)) },
            archiveError(arc.file.name) { pw ->
                val a = arc.withPassword(pw)
                pane.updateArchive(a)
                extractFromArchive(pane, entries, dest, a)
            }
        ) { n -> toast("Rozbaleno: ${Fmt.items(n)} do „${dest.name}“") }
    }

    private fun passwordDialog(files: List<File>, encrypt: Boolean) {
        val v = layoutInflater.inflate(R.layout.dialog_password, null)
        val p1 = v.findViewById<EditText>(R.id.pass1)
        val p2 = v.findViewById<EditText>(R.id.pass2)
        val del = v.findViewById<CheckBox>(R.id.deleteOriginal)
        if (!encrypt) {
            p2.visibility = View.GONE
            del.text = "Po dešifrování smazat zašifrovaný soubor"
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(if (encrypt) "Zašifrovat (${Fmt.items(files.size)})" else "Dešifrovat")
            .setView(v)
            .setPositiveButton(if (encrypt) "Zašifrovat" else "Dešifrovat") { _, _ ->
                val a = p1.text.toString()
                val deleteOriginal = del.isChecked
                when {
                    encrypt && a.length < 4 -> toast("Heslo musí mít aspoň 4 znaky")
                    encrypt && a != p2.text.toString() -> toast("Hesla se neshodují")
                    a.isEmpty() -> toast("Zadej heslo")
                    encrypt -> runTask("Šifrování", { p -> Crypto.encryptAll(files, a.toCharArray(), deleteOriginal, p) }) {
                        toast("Zašifrováno: ${Fmt.items(it)}")
                    }
                    else -> runTask("Dešifrování", { p -> Crypto.decryptAll(files, a.toCharArray(), deleteOriginal, p) }) {
                        toast("Dešifrováno: ${Fmt.items(it)}")
                    }
                }
            }
            .setNegativeButton("Zrušit", null)
            .show()
    }

    private fun properties(files: List<File>) {
        val info = TextView(this).apply { setTextIsSelectable(true) }
        val hashView = TextView(this).apply {
            setTextIsSelectable(true)
            textSize = 12f
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(12), dp(24), 0)
            addView(info)
            addView(hashView)
        }
        val head = StringBuilder()
        if (files.size == 1) {
            val f = files[0]
            head.append("Název: ${f.name}\n")
            head.append("Umístění: ${f.parent}\n")
            head.append("Typ: ${if (f.isDirectory) "složka" else FileTypes.mime(f.name)}\n")
            head.append("Změněno: ${Fmt.date(f.lastModified())}\n")
            head.append("Práva: ${if (f.canRead()) "r" else "-"}${if (f.canWrite()) "w" else "-"}${if (f.canExecute()) "x" else "-"}\n")
            if (FileOps.isLink(f)) head.append("Odkaz na: ${runCatching { f.canonicalPath }.getOrDefault("?")}\n")
        } else {
            head.append("Vybráno: ${Fmt.items(files.size)}\n")
        }
        info.text = "${head}Velikost: počítám…"
        val p = Progress(main) { _, _, _ -> }
        val builder = MaterialAlertDialogBuilder(this)
            .setTitle("Vlastnosti")
            .setView(box)
            .setPositiveButton("Zavřít", null)
        val single = files.size == 1 && files[0].isFile
        if (single) builder.setNeutralButton("SHA-256", null)
        val dlg = builder.create()
        dlg.setOnDismissListener { p.cancelled = true }
        dlg.setOnShowListener {
            dlg.getButton(DialogInterface.BUTTON_NEUTRAL)?.setOnClickListener { b ->
                b.isEnabled = false
                hashView.text = "\nSHA-256: počítám…"
                bg.execute {
                    val h = runCatching { FileOps.hash(files[0], "SHA-256", p) }.getOrElse { it.message ?: "chyba" }
                    main.post { hashView.text = "\nSHA-256:\n$h" }
                }
            }
        }
        dlg.show()
        bg.execute {
            val st = runCatching { FileOps.stats(files, p) }.getOrNull() ?: return@execute
            main.post {
                val dirs = if (st[2] > 0) ", složek: ${st[2]}" else ""
                info.text = "${head}Velikost: ${Fmt.size(st[0])} (${"%,d".format(st[0])} B)\nSouborů: ${st[1]}$dirs"
            }
        }
    }

    // ---------- otevírání ----------

    private fun uriFor(f: File): Uri = FileProvider.getUriForFile(this, "$packageName.files", f)

    fun openFile(f: File, from: FilePane?) {
        if (pickMode) {
            returnPick(listOf(f))
            return
        }
        val ext = FileTypes.ext(f.name)
        when {
            f.name.endsWith(Crypto.EXT) -> passwordDialog(listOf(f), encrypt = false)
            ext == "apk" -> openExternal(f, chooser = false)
            Archive.typeOf(f) != null && from != null -> browseArchive(from, f)
            ext == "gz" || Archive.typeOf(f) != null -> MaterialAlertDialogBuilder(this)
                .setTitle(f.name)
                .setItems(arrayOf<CharSequence>("Rozbalit sem", "Otevřít v jiné aplikaci")) { _, w ->
                    if (w == 0) extract(f) else openExternal(f, chooser = true)
                }
                .show()
            FileTypes.kind(f.name, false) == Kind.IMAGE -> openViewer(f, from)
            ext in FileTypes.TEXT || (ext.isEmpty() && f.length() < 512 * 1024) -> openEditor(f)
            FileTypes.mime(f.name) == "*/*" -> MaterialAlertDialogBuilder(this)
                .setTitle(f.name)
                .setItems(arrayOf<CharSequence>("Otevřít jako text", "Vybrat aplikaci")) { _, w ->
                    if (w == 0) openEditor(f) else openExternal(f, chooser = true)
                }
                .show()
            else -> openExternal(f, chooser = false)
        }
    }

    /** V režimu výběru jen soubory odpovídající požadovanému typu. */
    fun acceptFile(f: File): Boolean {
        if (!pickMode || pickMime == "*/*" || f.isDirectory) return true
        val m = FileTypes.mime(f.name)
        return m == pickMime || (pickMime.endsWith("/*") && m.startsWith(pickMime.dropLast(1)))
    }

    private fun returnPick(files: List<File>) {
        if (files.isEmpty()) return
        val uris = files.map { uriFor(it) }
        val data = Intent().setData(uris[0]).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (uris.size > 1 || pickMultiple) {
            val cd = ClipData.newRawUri(null, uris[0])
            uris.drop(1).forEach { cd.addItem(ClipData.Item(it)) }
            data.clipData = cd
        }
        setResult(RESULT_OK, data)
        finish()
    }

    private fun openViewer(f: File, from: FilePane?) {
        var list = from?.adapter?.items
            ?.filter { it.kind == Kind.IMAGE && it.file != null }
            ?.map { it.file!!.path }
            ?: emptyList()
        var index = list.indexOf(f.path)
        if (index < 0) {
            list = listOf(f.path)
            index = 0
        } else if (list.size > 2000) {
            // limit velikosti Intentu
            val from0 = (index - 1000).coerceAtLeast(0)
            list = list.subList(from0, (from0 + 2000).coerceAtMost(list.size))
            index -= from0
        }
        startActivity(
            Intent(this, ImageViewerActivity::class.java)
                .putStringArrayListExtra(ImageViewerActivity.EXTRA_PATHS, ArrayList(list))
                .putExtra(ImageViewerActivity.EXTRA_INDEX, index)
        )
    }

    private fun openEditor(f: File) {
        startActivity(Intent(this, TextEditorActivity::class.java).putExtra(TextEditorActivity.EXTRA_PATH, f.path))
    }

    private fun openExternal(f: File, chooser: Boolean) {
        val mime = FileTypes.mime(f.name)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uriFor(f), mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        try {
            startActivity(if (chooser) Intent.createChooser(intent, "Otevřít v…") else intent)
        } catch (e: ActivityNotFoundException) {
            MaterialAlertDialogBuilder(this)
                .setMessage("Na tenhle typ souboru tu není žádná aplikace.")
                .setPositiveButton("Otevřít jako text") { _, _ -> openEditor(f) }
                .setNegativeButton("Zavřít", null)
                .show()
        }
    }

    private fun share(files: List<File>) {
        val uris = ArrayList(files.map { uriFor(it) })
        val intent = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).apply {
                type = FileTypes.mime(files[0].name).let { if (it == "*/*") "application/octet-stream" else it }
                putExtra(Intent.EXTRA_STREAM, uris[0])
            }
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "*/*"
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            }
        }
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(intent, "Sdílet"))
    }

    // ---------- hledání a nástroje ----------

    private fun showSearch() {
        val pane = active
        val root = pane.currentDir
        input("Hledat v „${root.name.ifEmpty { "/" }}“", "", false, "název, nebo maska *.jpg") { q ->
            val hidden = prefs.showHidden
            runTask("Hledání", { p -> FileOps.search(root, q, hidden, p).map { Entry.of(it) } }) { res ->
                pane.showVirtual(FilePane.Mode.SEARCH, "Hledání „$q“", res, "Nalezeno: ${Fmt.items(res.size)}")
            }
        }
    }

    private fun findLargest() {
        val pane = active
        val root = pane.currentDir
        runTask("Hledám největší soubory", { p -> FileOps.largest(root, p).map { Entry.of(it) } }) { res ->
            pane.showVirtual(
                FilePane.Mode.SEARCH,
                "Největší v „${root.name.ifEmpty { "/" }}“",
                res,
                "Celkem ${Fmt.size(res.sumOf { it.size })}"
            )
        }
    }

    private fun analyze() {
        val pane = active
        val dir = pane.currentDir
        val hidden = prefs.showHidden
        runTask("Analýza složky", { p ->
            val res = FileOps.analyze(dir, hidden, p)
            val total = res.sumOf { it.second }
            val entries = res.map { (f, size) ->
                val pct = if (total > 0) size * 100.0 / total else 0.0
                Entry.of(f, note = "${Fmt.size(size)} · ${String.format(Locale.getDefault(), "%.1f", pct)} %", size = size)
            }
            entries to total
        }) { (entries, total) ->
            pane.showVirtual(
                FilePane.Mode.ANALYSIS,
                "Analýza „${dir.name.ifEmpty { "/" }}“",
                entries,
                "Celkem ${Fmt.size(total)} · ${Fmt.items(entries.size)}"
            )
        }
    }

    private fun showCategory(cat: Categories.Cat) {
        val pane = active
        val hidden = prefs.showHidden
        runTask(cat.title, { p -> Categories.query(this, cat, hidden, p).map { Entry.of(it) } }) { res ->
            pane.showVirtual(
                FilePane.Mode.SEARCH, cat.title, res,
                "${Fmt.items(res.size)} · ${Fmt.size(res.sumOf { it.size })}"
            )
        }
    }

    private fun comparePanes() {
        val a = panes[0]
        val b = panes[1]
        if (a.mode != FilePane.Mode.DIR || b.mode != FilePane.Mode.DIR) {
            toast("Oba panely musí ukazovat složku")
            return
        }
        val da = a.currentDir
        val db = b.currentDir
        if (da.path == db.path) {
            toast("Oba panely ukazují stejnou složku")
            return
        }
        runTask("Porovnávání", { p -> FolderSync.compare(da, db, p) }) { d -> showDiff(d) }
    }

    private fun showDiff(d: FolderSync.Diff) {
        val na = d.a.name.ifEmpty { "/" }
        val nb = d.b.name.ifEmpty { "/" }
        val msg = buildString {
            append("Stejné: ${d.same}\n\n")
            append("Jen v „$na“: ${d.onlyA.size}\n")
            append("Novější v „$na“: ${d.newerA.size}\n\n")
            append("Jen v „$nb“: ${d.onlyB.size}\n")
            append("Novější v „$nb“: ${d.newerB.size}")
        }
        val differs = d.onlyA.size + d.onlyB.size + d.newerA.size + d.newerB.size > 0
        val b = MaterialAlertDialogBuilder(this)
            .setTitle("Porovnání složek")
            .setMessage(msg)
            .setNegativeButton("Zavřít", null)
        if (differs) {
            b.setNeutralButton("Ukázat rozdíly") { _, _ -> showDiffLists(d) }
            b.setPositiveButton("Synchronizovat…") { _, _ -> syncDialog(d) }
        }
        b.show()
    }

    private fun showDiffLists(d: FolderSync.Diff) {
        fun entries(root: File, only: List<String>, newer: List<String>) =
            only.map { Entry.of(File(root, it), note = "jen tady · $it") } +
                    newer.map { Entry.of(File(root, it), note = "novější tady · $it") }
        if (prefs.layoutMode == 3) {
            prefs.layoutMode = 0
            applyLayout()
            invalidateOptionsMenu()
        }
        val ea = entries(d.a, d.onlyA, d.newerA)
        val eb = entries(d.b, d.onlyB, d.newerB)
        panes[0].showVirtual(FilePane.Mode.SEARCH, "Rozdíly: ${d.a.name}", ea, "Rozdílů: ${ea.size}")
        panes[1].showVirtual(FilePane.Mode.SEARCH, "Rozdíly: ${d.b.name}", eb, "Rozdílů: ${eb.size}")
    }

    private fun syncDialog(d: FolderSync.Diff) {
        val na = d.a.name.ifEmpty { "/" }
        val nb = d.b.name.ifEmpty { "/" }
        val cb = CheckBox(this).apply { text = "V cíli smazat (do koše), co ve zdroji není" }
        val box = FrameLayout(this).apply {
            setPadding(dp(20), 0, dp(24), 0)
            addView(cb)
        }
        val dirs = arrayOf<CharSequence>(
            "„$na“ → „$nb“ (${d.onlyA.size + d.newerA.size} souborů)",
            "„$nb“ → „$na“ (${d.onlyB.size + d.newerB.size} souborů)"
        )
        MaterialAlertDialogBuilder(this)
            .setTitle("Synchronizovat")
            .setItems(dirs) { _, w ->
                val fromA = w == 0
                val del = cb.isChecked
                val roots = Storage.roots(this)
                runTask("Synchronizace", { p -> FolderSync.sync(d, fromA, del, roots, p) }) { r ->
                    toast("Zkopírováno: ${r[0]}" + if (del) ", do koše: ${r[1]}" else "")
                }
            }
            .setView(box)
            .setNegativeButton("Zrušit", null)
            .show()
    }

    private fun pinShortcut(dir: File) {
        if (!ShortcutManagerCompat.isRequestPinShortcutSupported(this)) {
            toast("Launcher zástupce nepodporuje")
            return
        }
        val i = Intent(this, MainActivity::class.java)
            .setAction(ACTION_OPEN_DIR)
            .putExtra(EXTRA_DIR, dir.path)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        val info = ShortcutInfoCompat.Builder(this, "dir:${dir.path}")
            .setShortLabel(dir.name.ifEmpty { "/" })
            .setLongLabel(dir.path)
            .setIcon(IconCompat.createWithResource(this, R.mipmap.ic_launcher))
            .setIntent(i)
            .build()
        ShortcutManagerCompat.requestPinShortcut(this, info, null)
    }

    private fun settings() {
        val themes = arrayOf<CharSequence>("Podle systému", "Světlý", "Tmavý")
        val starts = arrayOf<CharSequence>("Poslední otevřená složka", "Interní úložiště", "Pevná složka")
        val startText = starts[prefs.startMode].toString() +
                if (prefs.startMode == 2) " (${File(prefs.startPath ?: "/").name.ifEmpty { "/" }})" else ""
        val items = arrayOf<CharSequence>(
            "Motiv: ${themes[prefs.theme]}",
            "Start: $startText",
            "Návrhy klávesnice v editoru: ${if (prefs.editorSuggestions) "zapnuto" else "vypnuto"}",
            "Záznamy chyb"
        )
        MaterialAlertDialogBuilder(this)
            .setTitle("Nastavení")
            .setItems(items) { _, w ->
                when (w) {
                    0 -> MaterialAlertDialogBuilder(this)
                        .setTitle("Motiv")
                        .setSingleChoiceItems(themes, prefs.theme) { d, i ->
                            prefs.theme = i
                            d.dismiss()
                            App.applyTheme(i)
                        }
                        .show()
                    1 -> MaterialAlertDialogBuilder(this)
                        .setTitle("Po spuštění otevřít")
                        .setSingleChoiceItems(starts, prefs.startMode) { d, i ->
                            prefs.startMode = i
                            if (i == 2) {
                                prefs.startPath = active.currentDir.path
                                toast("Startovní složka: ${active.currentDir.name.ifEmpty { "/" }}")
                            }
                            d.dismiss()
                            settings()
                        }
                        .show()
                    2 -> {
                        prefs.editorSuggestions = !prefs.editorSuggestions
                        settings()
                    }
                    3 -> showLogs()
                }
            }
            .setPositiveButton("Zavřít", null)
            .show()
    }

    private fun showLogs() {
        val files = CrashLog.files(this)
        if (files.isEmpty()) {
            toast("Žádné záznamy")
            return
        }
        val names = Array<CharSequence>(files.size) { files[it].name.removeSuffix(".txt") }
        MaterialAlertDialogBuilder(this)
            .setTitle("Záznamy chyb")
            .setItems(names) { _, w ->
                val f = files[w]
                MaterialAlertDialogBuilder(this)
                    .setTitle(f.name)
                    .setItems(arrayOf<CharSequence>("Zobrazit", "Sdílet")) { _, a ->
                        if (a == 0) openEditor(f) else share(listOf(f))
                    }
                    .show()
            }
            .setNeutralButton("Smazat vše") { _, _ ->
                CrashLog.clear(this)
                toast("Smazáno")
            }
            .setPositiveButton("Zavřít", null)
            .show()
    }

    private fun about() {
        val ver = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "?"
        MaterialAlertDialogBuilder(this)
            .setTitle("PFile $ver")
            .setMessage("Správce souborů. Bez internetu, bez sběru dat.")
            .setPositiveButton("OK", null)
            .show()
    }

    // ---------- záložky a boční panel ----------

    private fun addBookmark(f: File) {
        val l = prefs.bookmarks.toMutableList()
        if (f.path !in l) {
            l.add(f.path)
            prefs.bookmarks = l
        }
        buildDrawer()
        toast("Přidáno do záložek")
    }

    private fun removeBookmarks() {
        val l = prefs.bookmarks
        if (l.isEmpty()) return
        val checked = BooleanArray(l.size)
        val names = Array<CharSequence>(l.size) { l[it] }
        MaterialAlertDialogBuilder(this)
            .setTitle("Odebrat záložky")
            .setMultiChoiceItems(names, checked) { _, i, c -> checked[i] = c }
            .setPositiveButton("Odebrat") { _, _ ->
                prefs.bookmarks = l.filterIndexed { i, _ -> !checked[i] }
                buildDrawer()
            }
            .setNegativeButton("Zrušit", null)
            .show()
    }

    private fun buildDrawer() {
        val m = nav.menu
        m.clear()
        navTargets.clear()
        var id = 1000
        fun add(sub: Menu, title: String, icon: Int, f: File) {
            sub.add(0, id, 0, title).setIcon(icon)
            navTargets[id] = f
            id++
        }

        val st = m.addSubMenu("Úložiště")
        Storage.roots(this).forEachIndexed { i, f ->
            if (i == 0) add(st, "Interní úložiště", R.drawable.ic_phone, f)
            else add(st, "Karta ${f.name}", R.drawable.ic_sd, f)
        }
        add(st, "Kořen systému", R.drawable.ic_folder, File("/"))

        val fo = m.addSubMenu("Složky")
        listOf(
            Environment.DIRECTORY_DOWNLOADS to "Stažené",
            Environment.DIRECTORY_DCIM to "Fotoaparát",
            Environment.DIRECTORY_PICTURES to "Obrázky",
            Environment.DIRECTORY_DOCUMENTS to "Dokumenty",
            Environment.DIRECTORY_MUSIC to "Hudba",
            Environment.DIRECTORY_MOVIES to "Videa"
        ).forEach { (d, n) ->
            @Suppress("DEPRECATION")
            val f = Environment.getExternalStoragePublicDirectory(d)
            add(fo, n, R.drawable.ic_folder, f)
        }

        val cs = m.addSubMenu("Kategorie")
        Categories.Cat.entries.forEach { c ->
            val icon = when (c) {
                Categories.Cat.IMAGES -> R.drawable.ic_image
                Categories.Cat.VIDEOS -> R.drawable.ic_video
                Categories.Cat.AUDIO -> R.drawable.ic_audio
                Categories.Cat.DOCS -> R.drawable.ic_text
                Categories.Cat.APKS -> R.drawable.ic_apk
                Categories.Cat.ARCHIVES -> R.drawable.ic_archive
                Categories.Cat.RECENT -> R.drawable.ic_restore
            }
            cs.add(0, NAV_CAT + c.ordinal, 0, c.title).setIcon(icon)
        }

        val bm = prefs.bookmarks
        val bs = m.addSubMenu("Záložky")
        bm.forEach { add(bs, File(it).name.ifEmpty { it }, R.drawable.ic_bookmark, File(it)) }
        bs.add(0, NAV_ADD_BM, 0, "Přidat aktuální složku").setIcon(R.drawable.ic_add)
        if (bm.isNotEmpty()) bs.add(0, NAV_DEL_BM, 0, "Odebrat záložky").setIcon(R.drawable.ic_delete)

        val tools = m.addSubMenu("Nástroje")
        tools.add(0, NAV_SEARCH, 0, "Hledat").setIcon(R.drawable.ic_search)
        tools.add(0, NAV_ANALYZE, 0, "Analýza složky").setIcon(R.drawable.ic_pie)
        tools.add(0, NAV_LARGEST, 0, "Největší soubory").setIcon(R.drawable.ic_pie)
        tools.add(0, NAV_TRASH, 0, "Koš").setIcon(R.drawable.ic_delete)
        tools.add(0, NAV_EMPTY_TRASH, 0, "Vysypat koš").setIcon(R.drawable.ic_delete)
        tools.add(0, NAV_COMPARE, 0, "Porovnat panely").setIcon(R.drawable.ic_columns)
        tools.add(0, NAV_SETTINGS, 0, "Nastavení").setIcon(R.drawable.ic_settings)
        tools.add(0, NAV_ABOUT, 0, "O aplikaci").setIcon(R.drawable.ic_info)
    }

    private fun onNavItem(item: MenuItem) {
        navTargets[item.itemId]?.let {
            if (it.isDirectory) active.navigate(it) else toast("Složka neexistuje")
            return
        }
        val cat = item.itemId - NAV_CAT
        if (cat in Categories.Cat.entries.indices) {
            showCategory(Categories.Cat.entries[cat])
            return
        }
        when (item.itemId) {
            NAV_COMPARE -> comparePanes()
            NAV_SETTINGS -> settings()
            NAV_ADD_BM -> addBookmark(active.currentDir)
            NAV_DEL_BM -> removeBookmarks()
            NAV_SEARCH -> showSearch()
            NAV_LARGEST -> findLargest()
            NAV_ANALYZE -> analyze()
            NAV_TRASH -> showTrash()
            NAV_EMPTY_TRASH -> emptyTrash()
            NAV_ABOUT -> about()
        }
    }

    companion object {
        private const val NAV_ADD_BM = 1
        private const val NAV_DEL_BM = 2
        private const val NAV_SEARCH = 3
        private const val NAV_LARGEST = 4
        private const val NAV_ABOUT = 5
        private const val NAV_ANALYZE = 6
        private const val NAV_TRASH = 7
        private const val NAV_EMPTY_TRASH = 8
        private const val NAV_COMPARE = 9
        private const val NAV_SETTINGS = 10
        private const val NAV_CAT = 100
        const val TRASH_DAYS = 30
        const val ACTION_OPEN_DIR = "com.pekispace.pekifile.OPEN_DIR"
        const val EXTRA_DIR = "dir"
    }
}
