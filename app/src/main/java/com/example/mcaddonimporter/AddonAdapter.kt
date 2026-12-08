package com.example.mcaddonimporter

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

data class Addon(
    val name: String,
    val uri: Uri,
    val size: Long,
    val date: Long,
    val packName: String? = null,
    val version: String? = null,
    val kind: String? = null,
    val iconPath: String? = null,
    val isNew: Boolean = false
)

class AddonAdapter(
    private val scope: CoroutineScope,
    private val onImport: (Addon) -> Unit,
    private val onDelete: (Addon) -> Unit,
    private val onSelectionChanged: (Int) -> Unit
) : ListAdapter<Addon, AddonAdapter.VH>(DIFF) {

    private var all: List<Addon> = emptyList()
    private var query: String = ""
    private val iconCache = LruCache<String, Bitmap>(64)

    val selected = mutableSetOf<Uri>()

    var selectionMode = false
        set(value) {
            if (field == value) return
            field = value
            if (!value) {
                selected.clear()
                onSelectionChanged(0)
            }
            notifyDataSetChanged()
        }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val icon: ImageView = v.findViewById(R.id.addonIcon)
        val name: TextView = v.findViewById(R.id.addonName)
        val info: TextView = v.findViewById(R.id.addonInfo)
        val badge: TextView = v.findViewById(R.id.badgeNew)
        val check: CheckBox = v.findViewById(R.id.check)
        var iconJob: Job? = null

        init {
            // Il tap sulla checkbox deve passare alla card, altrimenti si desincronizza
            check.isClickable = false
            check.isFocusable = false
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_addon, parent, false)
        return VH(v)
    }

    override fun onBindViewHolder(h: VH, position: Int) {
        val a = getItem(position)
        val isSel = a.uri in selected

        h.name.text = a.packName ?: a.name

        val parts = mutableListOf<String>()
        a.version?.let { parts.add("v$it") }
        a.kind?.let { parts.add(it) }
        parts.add(String.format(Locale.getDefault(), "%.2f MB", a.size / (1024.0 * 1024.0)))
        h.info.text = parts.joinToString("  •  ")

        h.badge.visibility = if (a.isNew) View.VISIBLE else View.GONE
        h.check.visibility = if (selectionMode) View.VISIBLE else View.GONE
        h.check.isChecked = isSel

        loadIcon(h, a.iconPath, position)

        val card = h.itemView as MaterialCardView
        card.strokeColor = MaterialColors.getColor(
            h.itemView, com.google.android.material.R.attr.colorPrimary
        )
        card.strokeWidth = if (isSel)
            (3 * h.itemView.resources.displayMetrics.density).toInt() else 0

        h.itemView.setOnClickListener {
            if (selectionMode) toggleSelection(a) else onImport(a)
        }
        h.itemView.setOnLongClickListener { onDelete(a); true }
    }

    private fun loadIcon(h: VH, path: String?, position: Int) {
        h.iconJob?.cancel()
        h.iconJob = null
        if (path == null) {
            h.icon.setImageDrawable(null)
            return
        }
        iconCache.get(path)?.let {
            h.icon.setImageBitmap(it)
            return
        }
        h.icon.setImageDrawable(null)
        h.iconJob = scope.launch {
            val bmp = withContext(Dispatchers.IO) {
                runCatching { BitmapFactory.decodeFile(path) }.getOrNull()
                    ?.also { iconCache.put(path, it) }
            }
            // Aggiorna solo se la riga non è stata riciclata nel frattempo
            if (bmp != null && h.bindingAdapterPosition == position) {
                h.icon.setImageBitmap(bmp)
            }
        }
    }

    fun update(list: List<Addon>) {
        all = list
        applyFilter()
    }

    fun filter(q: String) {
        query = q
        applyFilter()
    }

    private fun applyFilter() {
        val shown = if (query.isBlank()) all
        else all.filter {
            it.name.contains(query, true) ||
                    it.packName?.contains(query, true) == true
        }
        submitList(shown)
    }

    fun selectedAddons(): List<Addon> = all.filter { it.uri in selected }

    fun toggleSelection(a: Addon) {
        if (!selected.remove(a.uri)) selected.add(a.uri)
        onSelectionChanged(selected.size)
        val idx = currentList.indexOfFirst { it.uri == a.uri }
        if (idx >= 0) notifyItemChanged(idx)
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<Addon>() {
            override fun areItemsTheSame(a: Addon, b: Addon) = a.uri == b.uri
            override fun areContentsTheSame(a: Addon, b: Addon) = a == b
        }
    }
}
