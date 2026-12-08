package com.example.mcaddonimporter

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import org.json.JSONArray
import org.json.JSONObject

object MojangWorlds {

    enum class PackKind(val label: String) { BP("BP"), RP("RP") }

    data class ActiveRef(val uuid: String, val version: List<Int>)

    data class InstalledPack(
        val uuid: String,
        val name: String,
        val version: List<Int>,
        val kind: PackKind
    ) {
        fun toRef(): ActiveRef = ActiveRef(uuid, version.ifEmpty { listOf(0, 0, 0) })
    }

    data class World(
        val folderName: String,
        val name: String,
        val iconUri: Uri?,
        val activeBp: Int,
        val activeRp: Int
    )

    data class ActivePacks(val bp: List<ActiveRef>, val rp: List<ActiveRef>)

    fun loadWorlds(context: Context, mojangUri: Uri): List<World> {
        val root = DocumentFile.fromTreeUri(context, mojangUri) ?: return emptyList()
        val worldsRoot = root.findFile("minecraftWorlds") ?: return emptyList()
        val out = mutableListOf<World>()

        for (dir in worldsRoot.listFiles()) {
            if (!dir.isDirectory) continue
            val folder = dir.name ?: continue
            val name = readLevelName(context, dir) ?: folder
            val icon = dir.findFile("world_icon.jpeg")
                ?: dir.findFile("world_icon.jpg")
                ?: dir.findFile("world_icon.png")
            val active = readActive(context, dir)
            out.add(World(folder, name, icon?.uri, active.bp.size, active.rp.size))
        }
        return out.sortedBy { it.name.lowercase() }
    }

    fun loadInstalledPacks(context: Context, mojangUri: Uri): List<InstalledPack> {
        val root = DocumentFile.fromTreeUri(context, mojangUri) ?: return emptyList()
        val out = mutableListOf<InstalledPack>()

        val folders = listOf(
            "behavior_packs" to PackKind.BP,
            "resource_packs" to PackKind.RP
        )

        for ((folderName, kind) in folders) {
            val folder = root.findFile(folderName) ?: continue
            for (packDir in folder.listFiles()) {
                if (!packDir.isDirectory) continue
                val manifest = packDir.findFile("manifest.json") ?: continue
                val bytes = try {
                    context.contentResolver.openInputStream(manifest.uri)?.use { it.readBytes() }
                } catch (_: Exception) {
                    null
                } ?: continue

                val m = PackInfoReader.parseManifest(bytes) ?: continue
                val uuid = m.uuid ?: continue
                val name = m.name ?: packDir.name ?: uuid
                val version = m.versionArray.ifEmpty { listOf(0, 0, 0) }
                out.add(InstalledPack(uuid, name, version, kind))
            }
        }

        return out.sortedWith(compareBy({ it.kind.ordinal }, { it.name.lowercase() }))
    }

    fun readActive(context: Context, mojangUri: Uri, worldFolder: String): ActivePacks {
        val dir = findWorldDir(context, mojangUri, worldFolder)
            ?: return ActivePacks(emptyList(), emptyList())
        return readActive(context, dir)
    }

    fun writeActive(
        context: Context,
        mojangUri: Uri,
        worldFolder: String,
        bp: List<ActiveRef>,
        rp: List<ActiveRef>
    ): Boolean {
        val dir = findWorldDir(context, mojangUri, worldFolder) ?: return false
        return writeRefs(context, dir, "world_behavior_packs.json", bp) &&
                writeRefs(context, dir, "world_resource_packs.json", rp)
    }

    fun activatePacks(
        context: Context,
        mojangUri: Uri,
        worldFolder: String,
        packs: List<InstalledPack>
    ): Boolean {
        val dir = findWorldDir(context, mojangUri, worldFolder) ?: return false
        val active = readActive(context, dir)
        val bp = active.bp.toMutableList()
        val rp = active.rp.toMutableList()

        for (p in packs) {
            val ref = p.toRef()
            val list = if (p.kind == PackKind.BP) bp else rp
            val idx = list.indexOfFirst { it.uuid == p.uuid }
            if (idx >= 0) list[idx] = ref else list.add(ref)
        }

        return writeRefs(context, dir, "world_behavior_packs.json", bp) &&
                writeRefs(context, dir, "world_resource_packs.json", rp)
    }

    private fun findWorldDir(context: Context, mojangUri: Uri, worldFolder: String): DocumentFile? {
        val root = DocumentFile.fromTreeUri(context, mojangUri) ?: return null
        val worlds = root.findFile("minecraftWorlds") ?: return null
        val dir = worlds.findFile(worldFolder) ?: return null
        return if (dir.isDirectory) dir else null
    }

    private fun readLevelName(context: Context, worldDir: DocumentFile): String? {
        val file = worldDir.findFile("levelname.txt") ?: return null
        return try {
            context.contentResolver.openInputStream(file.uri)?.use {
                it.readBytes().toString(Charsets.UTF_8).removePrefix("\uFEFF").trim()
            }?.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    private fun readActive(context: Context, worldDir: DocumentFile): ActivePacks =
        ActivePacks(
            bp = readRefs(context, worldDir, "world_behavior_packs.json"),
            rp = readRefs(context, worldDir, "world_resource_packs.json")
        )

    private fun readRefs(context: Context, worldDir: DocumentFile, fileName: String): List<ActiveRef> {
        val file = worldDir.findFile(fileName) ?: return emptyList()
        return try {
            val text = context.contentResolver.openInputStream(file.uri)?.use {
                it.readBytes().toString(Charsets.UTF_8)
            } ?: return emptyList()

            val arr = JSONArray(text)
            val out = mutableListOf<ActiveRef>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("pack_id").takeIf { it.isNotBlank() } ?: continue
                val vArr = obj.optJSONArray("version")
                val version = if (vArr != null) {
                    (0 until vArr.length()).map { vArr.optInt(it, 0) }
                } else {
                    listOf(0, 0, 0)
                }
                out.add(ActiveRef(id, version))
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun writeRefs(
        context: Context,
        worldDir: DocumentFile,
        fileName: String,
        refs: List<ActiveRef>
    ): Boolean {
        return try {
            val arr = JSONArray()
            for (ref in refs) {
                val obj = JSONObject()
                obj.put("pack_id", ref.uuid)
                obj.put("version", JSONArray(ref.version.ifEmpty { listOf(0, 0, 0) }))
                arr.put(obj)
            }

            val file = worldDir.findFile(fileName)
                ?: worldDir.createFile("application/json", fileName)
                ?: return false

            val out = context.contentResolver.openOutputStream(file.uri, "w") ?: return false
            out.use { it.write(arr.toString().toByteArray(Charsets.UTF_8)) }
            true
        } catch (_: Exception) {
            false
        }
    }
}
