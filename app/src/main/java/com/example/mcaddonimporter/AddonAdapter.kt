package com.example.mcaddonimporter

import android.net.Uri
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

data class Addon(val name: String, val uri: Uri, val size: Long, val date: Long)

class AddonAdapter(
    private var items: List<Addon>,
    private val onClick: (Addon) -> Unit,
    private val onLongClick: (Addon) -> Unit
) : RecyclerView.Adapter<AddonAdapter.VH>() {

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val name: TextView = v.findViewById(R.id.addonName)
        val info: TextView = v.findViewById(R.id.addonInfo)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_addon, parent, false)
        return VH(v)
    }

    override fun getItemCount() = items.size

    override fun onBindViewHolder(h: VH, position: Int) {
        val a = items[position]
        h.name.text = a.name
        val mb = a.size / (1024.0 * 1024.0)
        h.info.text = String.format("%.2f MB", mb)
        h.itemView.setOnClickListener { onClick(a) }
        h.itemView.setOnLongClickListener { onLongClick(a); true }
    }

    fun update(new: List<Addon>) {
        items = new
        notifyDataSetChanged()
    }
}
