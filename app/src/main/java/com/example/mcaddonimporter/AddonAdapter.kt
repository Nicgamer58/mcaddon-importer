package com.example.mcaddonimporter

import android.graphics.BitmapFactory
import android.net.Uri
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.card.MaterialCardView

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
    private val onImport: (Addon) -> Unit,
    private val onDelete: (Addon) -> Unit,
    private val onSelectionChanged: (Int) -> Unit
) : RecyclerView.Adapter<AddonAdapter.VH>() {

    private var all: List<Addon> = emptyList()
    private var shown: List<Addon> = emptyList()
    private var query: String = ""

    val selected = mutableSetOf<Uri>()

    var selectionMode = false
        set(value) {
            field = value
            if (!value) selected.clear()
            notifyDataSetChanged()
        }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val icon: ImageView = v.findViewById(R.id.addonIcon)
        val name: TextView = v.findViewById(R.id.addonName)
        val info: TextView = v.findViewById(R.id.addonInfo)
        val badge: TextView = v.findViewById(R.id.badgeNew)
        val check: CheckBox = v.findViewById(R.id.check)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_addon, parent, false)
        return VH(v)
    }

    override fun getItemCount() = shown.size

    override fun onBindViewHolder(h: VH, position: Int) {
        val a = shown[position]
        val isSel = selected.contains(a.uri)

        h.name.text = a.packName ?: a.name

        val parts = mutableListOf<String>()
        a.version?.let { parts.add("v$it") }
        a.kind?.let { parts.add(it) }
        parts.add(String.format("%.2f MB", a.size / (1024.0 * 1024.0)))
        h.info.text = parts.joinToString("  •  ")

        h.badge.visibility = if (a.isNew) View.VISIBLE else View.GONE
        h.check.visibility = if (selectionMode) View.VISIBLE else View.GONE
        h.check.isChecked = isSel

        if (a.iconPath != null) {
            h.icon.setImageBitmap(BitmapFactory.decodeFile(a.iconPath))
        } else {
            h.icon.setImageDrawable(null)
        }

        val card = h.itemView as MaterialCardView
        val tv = TypedValue()
        h.itemView.context.theme.resolveAttribute(
            com.google.android.material.R.attr.colorPrimary, tv, true
        )
        card.strokeColor = tv.data
        card.strokeWidth = if (isSel)
            (3 * h.itemView.resources.displayMetrics.density).toInt() else 0

        h.itemView.setOnClickListener {
            if (selectionMode) toggleSelection(a) else onImport(a)
        }
        h.itemView.setOnLongClickListener { onDelete(a); true }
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
        shown = if (query.isBlank()) all
        else all.filter {
            it.name.contains(query, true) ||
                    it.packName?.contains(query, true) == true
        }
        notifyDataSetChanged()
    }

    fun toggleSelection(a: Addon) {
        if (!selected.remove(a.uri)) selected.add(a.uri)
        onSelectionChanged(selected.size)
        notifyDataSetChanged()
    }
}
