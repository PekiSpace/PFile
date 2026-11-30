package com.pekispace.pfile

import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.color.MaterialColors
import java.io.File
import kotlin.math.abs

class FileAdapter(private val listener: Listener) : RecyclerView.Adapter<FileAdapter.VH>() {

    interface Listener {
        fun onItemClick(pos: Int)
        fun onItemSelectToggle(pos: Int)
        fun onItemLongPress(pos: Int)
        fun onItemDragStart(pos: Int, view: View)
    }

    var items: List<Entry> = emptyList()
        private set
    val selected = LinkedHashSet<String>()
    private var showPaths = false

    var grid = false
        set(v) {
            if (field == v) return
            field = v
            notifyDataSetChanged()
        }

    /** Složka, nad kterou se zrovna drží přetahované položky. */
    var dropKey: String? = null
        set(v) {
            if (field == v) return
            field = v
            notifyDataSetChanged()
        }

    fun submit(list: List<Entry>, paths: Boolean) {
        items = list
        showPaths = paths
        val valid = list.mapTo(HashSet()) { it.key }
        selected.retainAll(valid)
        notifyDataSetChanged()
    }

    /** Naposledy označená položka – od ní se počítá rozsah. */
    private var anchor: String? = null

    fun toggle(pos: Int) {
        val k = items.getOrNull(pos)?.key ?: return
        if (selected.remove(k)) {
            if (anchor == k) anchor = null
        } else {
            selected.add(k)
            anchor = k
        }
        notifyItemChanged(pos)
    }

    /** Označí všechno od naposledy označené položky po [pos] včetně. */
    fun selectRangeTo(pos: Int) {
        val k = items.getOrNull(pos)?.key ?: return
        val from = anchor?.let { a -> items.indexOfFirst { it.key == a } } ?: -1
        if (from < 0) {
            toggle(pos)
            return
        }
        for (i in minOf(from, pos)..maxOf(from, pos)) selected.add(items[i].key)
        anchor = k
        notifyDataSetChanged()
    }

    fun clearSelection() {
        anchor = null
        if (selected.isEmpty()) return
        selected.clear()
        notifyDataSetChanged()
    }

    fun selectAll() {
        items.forEach { selected.add(it.key) }
        notifyDataSetChanged()
    }

    /** Doplní výběr o všechno mezi první a poslední vybranou položkou. */
    fun selectRange() {
        val idx = items.indices.filter { items[it].key in selected }
        if (idx.size < 2) return
        for (i in idx.first()..idx.last()) selected.add(items[i].key)
        notifyDataSetChanged()
    }

    fun selectedEntries(): List<Entry> = items.filter { it.key in selected }

    fun selectedFiles(): List<File> = selectedEntries().mapNotNull { it.file }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val icon: ImageView = v.findViewById(R.id.icon)
        val name: TextView = v.findViewById(R.id.name)
        val info: TextView = v.findViewById(R.id.info)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val layout = if (viewType == 1) R.layout.item_grid else R.layout.item_file
        val v = LayoutInflater.from(parent.context).inflate(layout, parent, false)
        val h = VH(v)
        v.setOnClickListener {
            val p = h.bindingAdapterPosition
            if (p != RecyclerView.NO_POSITION) listener.onItemClick(p)
        }
        // dlouhý stisk = výběr, a když se pak prst pohne, začne přetahování
        val slop = ViewConfiguration.get(parent.context).scaledTouchSlop
        var armed = false
        var downX = 0f
        var downY = 0f
        v.setOnTouchListener { view, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.x
                    downY = ev.y
                    armed = false
                }
                MotionEvent.ACTION_MOVE -> if (armed && (abs(ev.x - downX) > slop || abs(ev.y - downY) > slop)) {
                    armed = false
                    val p = h.bindingAdapterPosition
                    if (p != RecyclerView.NO_POSITION) listener.onItemDragStart(p, view)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> armed = false
            }
            false
        }
        v.setOnLongClickListener { view ->
            val p = h.bindingAdapterPosition
            if (p != RecyclerView.NO_POSITION) {
                listener.onItemLongPress(p)
                armed = true
                view.parent?.requestDisallowInterceptTouchEvent(true)
            }
            true
        }
        h.icon.setOnClickListener {
            val p = h.bindingAdapterPosition
            if (p != RecyclerView.NO_POSITION) listener.onItemSelectToggle(p)
        }
        return h
    }

    override fun onBindViewHolder(h: VH, pos: Int) {
        val e = items[pos]
        h.name.text = e.name
        val date = if (e.modified > 0) Fmt.date(e.modified) else ""
        h.info.text = when {
            grid -> if (e.isDir) "" else Fmt.size(e.size)
            e.note != null -> e.note
            showPaths && e.isDir -> e.file?.parent ?: ""
            showPaths -> "${Fmt.size(e.size)} · ${e.file?.parent ?: ""}"
            e.isDir -> date
            date.isEmpty() -> Fmt.size(e.size)
            else -> "${Fmt.size(e.size)} · $date"
        }
        val sel = e.key in selected
        h.itemView.isActivated = sel
        if (e.key == dropKey) {
            h.itemView.setBackgroundColor(MaterialColors.getColor(h.itemView, com.google.android.material.R.attr.colorTertiaryContainer))
        } else {
            h.itemView.setBackgroundResource(R.drawable.item_bg)
        }
        h.itemView.alpha = if (e.hidden) 0.6f else 1f
        if (sel) {
            Thumbs.showCheck(h.icon, MaterialColors.getColor(h.icon, androidx.appcompat.R.attr.colorPrimary))
        } else {
            Thumbs.bind(h.icon, e)
        }
    }

    override fun getItemViewType(position: Int) = if (grid) 1 else 0

    override fun getItemCount() = items.size
}
