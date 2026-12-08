package com.example.mcaddonimporter

import android.content.res.ColorStateList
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.google.android.material.R as MaterialR

data class Addon(
    val name: String,
    val uri: Uri,
    val size: Long,
    val date: Long,
    val packName: String? = null,
    val version: String? = null,
    val kind: String? = null,
    val iconPath: String? = null,
    val isNew: Boolean = false,
    val manifests: List<PackInfoReader.Manifest> = emptyList(),
    val installed: Boolean = false
)

class AddonAdapter(
    private val scope: CoroutineScope,
    private val onImport: (Addon) -> Unit,
    private val onDetails: (Addon) -> Unit,
    private val onSelectionChanged: (Int) -> Unit
) : ListAdapter<Addon, AddonAdapter.VH>(DIFF) {

    enum class KindFilter { ALL, BP, RP, NEW }

    private var all: List<Addon> = emptyList()
    private var query: String = ""
    private val iconCache = LruCache<String, Bitmap>(64)

    val selected = mutableSetOf<Uri>()

    var shownCount = 0
        private set

    val filtersActive: Boolean
        get() = query.isNotBlank() || kindFilter != KindFilter.ALL

    var kindFilter = KindFilter.ALL
        set(value) {
            field = value
            applyFilter()
        }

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
        val badgeKind: TextView = v.findViewById(R.id.badgeKind)
        val badgeInstalled: TextView = v.findViewById(R.id.badgeInstalled)
        val badge: TextView = v.findViewById(R.id.badgeNew)
        val check: CheckBox = v.findViewById(R.id.check)
        var iconJob: Job? = null

        init {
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
        parts.add(String.format(Locale.getDefault(), "%.2f MB", a.size / (1024.0 * 1024.0)))
        if (a.date > 0) parts.add(DATE_FMT.format(Date(a.date)))
        h.info.text = parts.joinToString("  ·  ")

        val kindLabel = a.kind ?: if (a.name.endsWith(".mcworld", true)) "MONDO" else "PACK"
        h.badgeKind.text = kindLabel
        val bgAttr: Int
        val fgAttr: Int
        when {
            kindLabel.contains("BP") && kindLabel.contains("RP") -> {
                bgAttr = MaterialR.attr.colorSecondaryContainer
                fgAttr = MaterialR.attr.colorOnSecondaryContainer
            }
            kindLabel.contains("BP") -> {
                bgAttr = MaterialR.attr.colorPrimaryContainer
                fgAttr = MaterialR.attr.colorOnPrimaryContainer
            }
            kindLabel.contains("RP") -> {
                bgAttr = MaterialR.attr.colorTertiaryContainer
                fgAttr = MaterialR.attr.colorOnTertiaryContainer
            }
            else -> {
                bgAttr = MaterialR.attr.colorSurfaceVariant
                fgAttr = MaterialR.attr.colorOnSurfaceVariant
            }
        }
        h.badgeKind.backgroundTintList = ColorStateList.valueOf(MaterialColors.getColor(h.itemView, bgAttr))
        h.badgeKind.setTextColor(MaterialColors.getColor(h.itemView, fgAttr))

        h.badgeInstalled.visibility = if (a.installed) View.VISIBLE else View.GONE
        h.badgeInstalled.backgroundTintList =
            ColorStateList.valueOf(MaterialColors.getColor(h.itemView, MaterialR.attr.colorTertiaryContainer))
        h.badgeInstalled.setTextColor(MaterialColors.getColor(h.itemView, MaterialR.attr.colorOnTertiaryContainer))

        h.badge.visibility = if (a.isNew) View.VISIBLE else View.GONE
        h.badge.backgroundTintList = ColorStateList.valueOf(MaterialColors.getColor(h.itemView, MaterialR.attr.colorPrimary))
        h.badge.setTextColor(MaterialColors.getColor(h.itemView, MaterialR.attr.colorOnPrimary))

        h.check.visibility = if (selectionMode) View.VISIBLE else View.GONE
        h.check.isChecked = isSel

        loadIcon(h, a.iconPath, position)

        val card = h.itemView as MaterialCardView
        val density = h.itemView.resources.displayMetrics.density
        card.strokeWidth = ((if (isSel) 3 else 1) * density).toInt()
        card.strokeColor = MaterialColors.getColor(
            h.itemView,
            if (isSel) MaterialR.attr.colorPrimary else MaterialR.attr.colorOutlineVariant
        )

        h.itemView.setOnClickListener {
            if (selectionMode) toggleSelection(a) else onImport(a)
        }
        h.itemView.setOnLongClickListener { onDetails(a); true }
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
        val shown = all.filter { a ->
            val okKind = when (kindFilter) {
                KindFilter.ALL -> true
                KindFilter.BP -> a.kind?.contains("BP") == true
                KindFilter.RP -> a.kind?.contains("RP") == true
                KindFilter.NEW -> a.isNew
            }
            val okQuery = query.isBlank() ||
                    a.name.contains(query, true) ||
                    a.packName?.contains(query, true) == true
            okKind && okQuery
        }
        shownCount = shown.size
        submitList(shown)
    }

    fun selectedAddons(): List<Addon> = all.filter { it.uri in selected }

    fun toggleSelection(a: Addon) {
        if (!selected.remove(a.uri)) selected.add(a.uri)
        onSelectionChanged(selected.size)
        val idx = currentList.indexOfFirst { it.uri == a.uri }
        if (idx >= 0) notifyItemChanged(idx)
    }

    fun toggleSelectAllShown() {
        val shownUris = currentList.map { it.uri }
        if (shownUris.isNotEmpty() && selected.containsAll(shownUris)) {
            selected.removeAll(shownUris.toSet())
        } else {
            selected.addAll(shownUris)
        }
        onSelectionChanged(selected.size)
        notifyDataSetChanged()
    }

    companion object {
        private val DATE_FMT = SimpleDateFormat("d MMM", Locale.getDefault())

        private val DIFF = object : DiffUtil.ItemCallback<Addon>() {
            override fun areItemsTheSame(a: Addon, b: Addon) = a.uri == b.uri
            override fun areContentsTheSame(a: Addon, b: Addon) = a == b
        }
    }
}
