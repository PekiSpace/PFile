package com.pekispace.pekifile

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.color.MaterialColors
import java.io.File

class FileAdapter(private val listener: Listener) : RecyclerView.Adapter<FileAdapter.VH>() {

    interface Listener {
        fun onItemClick(pos: Int)
        fun onItemSelectToggle(pos: Int)
    }

    var items: List<Entry> = emptyList()
        private set
    val selected = LinkedHashSet<String>()
    private var showPaths = false

    fun submit(list: List<Entry>, paths: Boolean) {
        items = list
        showPaths = paths
        val valid = list.mapTo(HashSet()) { it.key }
        selected.retainAll(valid)
        notifyDataSetChanged()
    }

    fun toggle(pos: Int) {
        val k = items.getOrNull(pos)?.key ?: return
        if (!selected.remove(k)) selected.add(k)
        notifyItemChanged(pos)
    }

    fun clearSelection() {
        if (selected.isEmpty()) return
        selected.clear()
        notifyDataSetChanged()
    }

    fun selectAll() {
        items.forEach { selected.add(it.key) }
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
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_file, parent, false)
        val h = VH(v)
        v.setOnClickListener {
            val p = h.bindingAdapterPosition
            if (p != RecyclerView.NO_POSITION) listener.onItemClick(p)
        }
        v.setOnLongClickListener {
            val p = h.bindingAdapterPosition
            if (p != RecyclerView.NO_POSITION) listener.onItemSelectToggle(p)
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
            e.note != null -> e.note
            showPaths && e.isDir -> e.file?.parent ?: ""
            showPaths -> "${Fmt.size(e.size)} · ${e.file?.parent ?: ""}"
            e.isDir -> date
            date.isEmpty() -> Fmt.size(e.size)
            else -> "${Fmt.size(e.size)} · $date"
        }
        val sel = e.key in selected
        h.itemView.isActivated = sel
        h.itemView.alpha = if (e.hidden) 0.6f else 1f
        if (sel) {
            Thumbs.showCheck(h.icon, MaterialColors.getColor(h.icon, androidx.appcompat.R.attr.colorPrimary))
        } else {
            Thumbs.bind(h.icon, e)
        }
    }

    override fun getItemCount() = items.size
}
