package com.example.mcaddonimporter

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.documentfile.provider.DocumentFile
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var adapter: AddonAdapter
    private lateinit var emptyView: TextView
    private val prefs by lazy { getSharedPreferences("folders", MODE_PRIVATE) }

    private val pickFile = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        uri?.let { importToMinecraft(it) }
    }

    private val pickFolder = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        uri ?: return@registerForActivityResult
        contentResolver.takePersistableUriPermission(
            uri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        )
        val set = prefs.getStringSet("uris", mutableSetOf())!!.toMutableSet()
        set.add(uri.toString())
        prefs.edit().putStringSet("uris", set).apply()
        refresh()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        emptyView = findViewById(R.id.emptyView)
        val rv = findViewById<RecyclerView>(R.id.recycler)
        rv.layoutManager = LinearLayoutManager(this)
        adapter = AddonAdapter(emptyList(), { a -> importToMinecraft(a.uri) }, ::askDelete)
        rv.adapter = adapter

        findViewById<View>(R.id.btnAddFolder).setOnClickListener {
            pickFolder.launch(null)
        }
        findViewById<View>(R.id.btnPickFile).setOnClickListener {
            pickFile.launch("*/*")
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        val uris = prefs.getStringSet("uris", emptySet()) ?: emptySet()
        val found = mutableListOf<Addon>()
        for (u in uris) {
            val tree = DocumentFile.fromTreeUri(this, Uri.parse(u)) ?: continue
            for (f in tree.listFiles()) {
                val name = f.name ?: continue
                if (f.isFile &&
                    (name.endsWith(".mcaddon", true) || name.endsWith(".mcpack", true))
                ) {
                    found.add(Addon(name, f.uri, f.length(), f.lastModified()))
                }
            }
        }
        found.sortByDescending { it.date }
        adapter.update(found)
        emptyView.visibility = if (found.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun importToMinecraft(source: Uri) {
        try {
            val local = File(cacheDir, "import.mcaddon")
            contentResolver.openInputStream(source)?.use { input ->
                local.outputStream().use { input.copyTo(it) }
            } ?: run {
                Toast.makeText(this, "Impossibile leggere il file", Toast.LENGTH_LONG).show()
                return
            }

            val contentUri = FileProvider.getUriForFile(
                this, "$packageName.fileprovider", local
            )

            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(contentUri, "application/octet-stream")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                setPackage("com.mojang.minecraftpe")
            }

            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, "Minecraft non installato", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Errore: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun askDelete(a: Addon) {
        AlertDialog.Builder(this)
            .setTitle("Eliminare ${a.name}?")
            .setMessage("Il file verrà rimosso dalla memoria.")
            .setPositiveButton("Elimina") { _, _ ->
                val ok = DocumentFile.fromSingleUri(this, a.uri)?.delete() ?: false
                if (ok) {
                    Toast.makeText(this, "Eliminato", Toast.LENGTH_SHORT).show()
                    refresh()
                } else {
                    Toast.makeText(this, "Eliminazione non riuscita", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("Annulla", null)
            .show()
    }
}
