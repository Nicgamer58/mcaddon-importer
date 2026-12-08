package com.example.mcaddonimporter

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.zip.ZipInputStream

object DirectInstaller {

    data class Result(val success: Boolean, val message: String? = null, val files: Int = 0)

    private data class Target(val prefix: String, val dir: DocumentFile)

    suspend fun install(
        context: Context,
        source: Uri,
        displayName: String?,
        mojangUri: Uri,
        onProgress: (String) -> Unit
    ): Result = withContext(Dispatchers.IO) {
        try {
            val manifests = PackInfoReader.readManifests(context, source)
            if (manifests.isEmpty()) return@withContext Result(false, "manifest.json non trovato")
            val valid = manifests.filter { !it.uuid.isNullOrBlank() }
            if (valid.isEmpty()) return@withContext Result(false, "UUID mancante nel manifest")
            val mojang = DocumentFile.fromTreeUri(context, mojangUri)
                ?: return@withContext Result(false, "Cartella di Minecraft non accessibile")

            val cache = DirCache()
            val targets = valid.map { m ->
                val folderName = when {
                    m.kinds.contains("BP") -> "behavior_packs"
                    m.kinds.contains("RP") -> "resource_packs"
                    m.kinds.contains("SKIN") -> "skin_packs"
                    else -> "behavior_packs"
                }
                val root = cache.ensureDir(mojang, listOf(folderName))
                    ?: return@withContext Result(false, "Impossibile creare $folderName")
                val dir = cache.ensureDir(root, listOf(m.uuid!!))
                    ?: return@withContext Result(false, "Impossibile creare la cartella del pack")
                Target(m.prefix, dir)
            }

            var count = 0
            val label = displayName ?: "pack"
            context.contentResolver.openInputStream(source)?.use { raw ->
                ZipInputStream(raw.buffered()).use { zis ->
                    var e = zis.nextEntry
                    while (e != null) {
                        if (!e.isDirectory) {
                            val n = e.name.replace('\\', '/')
                            if (!n.startsWith("__MACOSX/") && !n.endsWith(".DS_Store")) {
                                val t = targets
                                    .filter { it.prefix.isEmpty() || n.startsWith(it.prefix + "/") }
                                    .maxByOrNull { it.prefix.length }
                                if (t != null) {
                                    val rel = if (t.prefix.isEmpty()) n else n.removePrefix(t.prefix + "/")
                                    val segs = rel.split('/').filter { it.isNotEmpty() }
                                    if (segs.isNotEmpty() && segs.none { it == ".." }) {
                                        val dir = cache.ensureDir(t.dir, segs.dropLast(1))
                                        if (dir != null) {
                                            val fname = segs.last()
                                            val existing = cache.findFile(dir, fname)
                                            val target = when {
                                                existing == null -> cache.createFile(dir, fname)
                                                existing.isFile -> existing
                                                else -> null
                                            }
                                            if (target != null) {
                                                context.contentResolver.openOutputStream(target.uri, "w")?.use { out ->
                                                    zis.copyTo(out)
                                                }
                                                count++
                                                if (count % 25 == 0) {
                                                    withContext(Dispatchers.Main) {
                                                        onProgress("$label · $count file…")
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        zis.closeEntry()
                        e = zis.nextEntry
                    }
                }
            } ?: return@withContext Result(false, "Impossibile leggere il file")

            Result(true, files = count)
        } catch (e: Exception) {
            Result(false, e.message ?: "Errore sconosciuto")
        }
    }

    private class DirCache {
        private val children = HashMap<String, MutableMap<String, DocumentFile>>()

        private fun load(dir: DocumentFile): MutableMap<String, DocumentFile> =
            children.getOrPut(dir.uri.toString()) {
                val map = HashMap<String, DocumentFile>()
                for (f in dir.listFiles()) map[f.name ?: ""] = f
                map
            }

        fun findFile(dir: DocumentFile, name: String): DocumentFile? = load(dir)[name]

        fun ensureDir(base: DocumentFile, segments: List<String>): DocumentFile? {
            var cur = base
            for (s in segments) {
                val map = load(cur)
                var next = map[s]
                if (next == null || !next.isDirectory) {
                    next = cur.createDirectory(s) ?: return null
                    map[s] = next
                }
                cur = next
            }
            return cur
        }

        fun createFile(dir: DocumentFile, name: String): DocumentFile? {
            val f = dir.createFile("application/octet-stream", name) ?: return null
            load(dir)[name] = f
            return f
        }
    }
}
