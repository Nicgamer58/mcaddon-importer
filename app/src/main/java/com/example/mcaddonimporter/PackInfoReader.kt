package com.example.mcaddonimporter

import android.content.Context
import android.net.Uri
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream

object PackInfoReader {

    data class PackInfo(
        val name: String?,
        val version: String?,
        val kind: String?,
        val iconPath: String?,
        val manifests: List<Manifest> = emptyList()
    )

    data class Manifest(
        val prefix: String,
        val name: String?,
        val uuid: String?,
        val version: String?,
        val kinds: Set<String>,
        val description: String? = null,
        val versionArray: List<Int> = emptyList()
    )

    fun readManifests(context: Context, uri: Uri): List<Manifest> =
        scan(context, uri, false).first

    fun read(context: Context, uri: Uri): PackInfo {
        val (manifests, icons) = scan(context, uri, true)
        if (manifests.isEmpty()) return PackInfo(null, null, null, null)

        val baseName = manifests.firstNotNullOfOrNull { it.name }
        val name = when {
            baseName == null -> null
            manifests.size > 1 -> "$baseName (+${manifests.size - 1})"
            else -> baseName
        }
        val version = manifests.firstNotNullOfOrNull { it.version }
        val kind = manifests.flatMap { it.kinds }.toSortedSet()
            .joinToString("+").ifBlank { null }

        val iconBytes = manifests.firstNotNullOfOrNull { icons[it.prefix] }
            ?: icons[""] ?: icons.values.firstOrNull()

        var iconPath: String? = null
        if (iconBytes != null) {
            val dir = File(context.cacheDir, "icons").apply { mkdirs() }
            val f = File(dir, "icon_${uri.toString().hashCode()}.png")
            if (!f.exists() || f.length() != iconBytes.size.toLong()) f.writeBytes(iconBytes)
            iconPath = f.absolutePath
        }

        return PackInfo(name, version, kind, iconPath, manifests)
    }

    private fun scan(
        context: Context,
        uri: Uri,
        wantIcons: Boolean
    ): Pair<List<Manifest>, Map<String, ByteArray>> {
        val manifests = mutableListOf<Manifest>()
        val icons = HashMap<String, ByteArray>()

        context.contentResolver.openInputStream(uri)?.use { raw ->
            ZipInputStream(raw.buffered()).use { zis ->
                var e = zis.nextEntry
                while (e != null) {
                    if (!e.isDirectory) {
                        val n = e.name.replace('\\', '/')
                        when {
                            n.endsWith("manifest.json", true) -> {
                                val prefix = n.dropLast("manifest.json".length).trim('/')
                                parseManifest(zis.readCapped(1024 * 1024), prefix)
                                    ?.let { manifests.add(it) }
                            }
                            wantIcons && n.endsWith("pack_icon.png", true) -> {
                                val prefix = n.dropLast("pack_icon.png".length).trim('/')
                                if (!icons.containsKey(prefix)) {
                                    icons[prefix] = zis.readCapped(4 * 1024 * 1024)
                                }
                            }
                        }
                    }
                    zis.closeEntry()
                    e = zis.nextEntry
                }
            }
        }
        return manifests to icons
    }

    fun parseManifest(bytes: ByteArray, prefix: String = ""): Manifest? = try {
        val json = JSONObject(String(bytes, Charsets.UTF_8).removePrefix("\uFEFF"))
        val header = json.optJSONObject("header")
        val name = header?.optString("name")?.takeIf { it.isNotBlank() }
        val uuid = header?.optString("uuid")?.takeIf { it.isNotBlank() }
        val description = header?.optString("description")?.takeIf { it.isNotBlank() }

        val versionArr = header?.optJSONArray("version")
        val versionArray = if (versionArr != null) {
            (0 until versionArr.length()).map { versionArr.optInt(it, 0) }
        } else {
            emptyList()
        }
        val version = versionArray.takeIf { it.isNotEmpty() }?.joinToString(".")

        val kinds = mutableSetOf<String>()
        json.optJSONArray("modules")?.let { mods ->
            for (i in 0 until mods.length()) {
                when (mods.optJSONObject(i)?.optString("type")) {
                    "data", "script" -> kinds.add("BP")
                    "resources", "client_data" -> kinds.add("RP")
                    "skin_pack" -> kinds.add("SKIN")
                }
            }
        }
        Manifest(prefix, name, uuid, version, kinds, description, versionArray)
    } catch (_: Exception) {
        null
    }

    private fun ZipInputStream.readCapped(maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) {
            val r = read(buf)
            if (r < 0) break
            out.write(buf, 0, r)
            if (out.size() >= maxBytes) break
        }
        return out.toByteArray()
    }
}
