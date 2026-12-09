package com.example.mcaddonimporter

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.color.MaterialColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.google.android.material.R as MaterialR

class WorldAdapter(
    private val scope: CoroutineScope,
    private val onClick: (MojangWorlds.World) -> Unit
) : ListAdapter<MojangWorlds.World, WorldAdapter.VH>(DIFF) {

    private val iconCache = LruCache<String, Bitmap>(32)

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val icon: ImageView = v.findViewById(R.id.worldIcon)
        val name: TextView = v.findViewById(R.id.worldName)
        val info: TextView = v.findViewById(R.id.worldInfo)
        var iconJob: Job? = null
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_world, parent, false)
        return VH(v)
    }

    override fun onBindViewHolder(h: VH, position: Int) {
        val w = getItem(position)
        h.name.text = w.name
        h.info.text = "${w.folderName} · ${w.activeBp} BP · ${w.activeRp} RP"
        loadIcon(h, w.iconUri, position)
        h.itemView.setOnClickListener { onClick(w) }
    }

    private fun loadIcon(h: VH, uri: Uri?, position: Int) {
        h.iconJob?.cancel()
        h.iconJob = null
        if (uri == null) {
            showPlaceholder(h)
            return
        }
        val key = uri.toString()
        iconCache.get(key)?.let {
            showBitmap(h, it)
            return
        }
        showPlaceholder(h)
        val context = h.itemView.context
        h.iconJob = scope.launch {
            val bmp = withContext(Dispatchers.IO) {
                runCatching { decodeIcon(context, uri) }.getOrNull()?.also { iconCache.put(key, it) }
            }
            if (bmp != null && h.bindingAdapterPosition == position) showBitmap(h, bmp)
        }
    }

    private fun showPlaceholder(h: VH) {
        val pad = (12 * h.itemView.resources.displayMetrics.density).toInt()
        h.icon.imageTintList = ColorStateList.valueOf(
            MaterialColors.getColor(h.itemView, MaterialR.attr.colorOnSurfaceVariant)
        )
        h.icon.setPadding(pad, pad, pad, pad)
        h.icon.scaleType = ImageView.ScaleType.CENTER_INSIDE
        h.icon.setImageResource(R.drawable.ic_world)
    }

    private fun showBitmap(h: VH, bmp: Bitmap) {
        h.icon.imageTintList = null
        h.icon.setPadding(0, 0, 0, 0)
        h.icon.scaleType = ImageView.ScaleType.CENTER_CROP
        h.icon.setImageBitmap(bmp)
    }

    private fun decodeIcon(context: Context, uri: Uri): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, bounds)
        }
        var sample = 1
        while (bounds.outWidth / sample > 192 || bounds.outHeight / sample > 192) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, opts)
        }
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<MojangWorlds.World>() {
            override fun areItemsTheSame(a: MojangWorlds.World, b: MojangWorlds.World) =
                a.folderName == b.folderName

            override fun areContentsTheSame(a: MojangWorlds.World, b: MojangWorlds.World) = a == b
        }
    }
}
