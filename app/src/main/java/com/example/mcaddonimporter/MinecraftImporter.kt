package com.example.mcaddonimporter

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import java.util.UUID

object MinecraftImporter {

    const val PACKAGE_RELEASE = "com.mojang.minecraftpe"
    const val PACKAGE_PREVIEW = "com.mojang.minecraftpreview"

    sealed class PrepareResult {
        data class Ready(val intent: Intent, val targetPackage: String) : PrepareResult()
        object MinecraftNotFound : PrepareResult()
        object ReadError : PrepareResult()
        data class Error(val message: String?) : PrepareResult()
    }

    /**
     * Copia il pack in cache con nome univoco e prepara l'Intent per Minecraft.
     * Prova prima Minecraft normale, poi Minecraft Preview.
     */
    fun prepare(context: Context, source: Uri, displayName: String?): PrepareResult {
        var local: File? = null
        return try {
            val dir = File(context.cacheDir, "imports").apply { mkdirs() }
            val ext = extensionOf(displayName)
            val safe = (displayName ?: "addon").substringBeforeLast('.')
                .replace(Regex("[^A-Za-z0-9._-]"), "_")
                .take(50)
                .ifBlank { "addon" }
            // Nome univoco: niente più sovrascritture nell'import multiplo
            val file = File(dir, "${UUID.randomUUID()}_$safe$ext")
            local = file

            context.contentResolver.openInputStream(source)?.use { input ->
                file.outputStream().use { input.copyTo(it) }
            } ?: run {
                file.delete()
                return PrepareResult.ReadError
            }

            val contentUri = FileProvider.getUriForFile(
                context, "${context.packageName}.fileprovider", file
            )
            val base = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(contentUri, "application/octet-stream")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }

            val pm = context.packageManager
            val target = listOf(PACKAGE_RELEASE, PACKAGE_PREVIEW).firstOrNull { pkg ->
                pm.resolveActivity(Intent(base).setPackage(pkg), 0) != null
            }
            if (target == null) {
                file.delete()
                return PrepareResult.MinecraftNotFound
            }

            PrepareResult.Ready(Intent(base).setPackage(target), target)
        } catch (_: SecurityException) {
            local?.delete()
            PrepareResult.ReadError
        } catch (e: Exception) {
            local?.delete()
            PrepareResult.Error(e.message)
        }
    }

    // Preserva l'estensione originale: Minecraft distingue .mcpack da .mcaddon
    private fun extensionOf(name: String?): String = when {
        name == null -> ".mcaddon"
        name.endsWith(".mcpack", true) -> ".mcpack"
        name.endsWith(".mcworld", true) -> ".mcworld"
        name.endsWith(".mctemplate", true) -> ".mctemplate"
        else -> ".mcaddon"
    }

    /** Elimina i file di importazione vecchi (default: più di 24 ore). */
    fun cleanupCache(context: Context, maxAgeMillis: Long = 24L * 60 * 60 * 1000) {
        val cutoff = System.currentTimeMillis() - maxAgeMillis
        File(context.cacheDir, "imports").listFiles()?.forEach {
            if (it.lastModified() < cutoff) it.delete()
        }
    }
}
