package com.example.mcaddonimporter

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.documentfile.provider.DocumentFile
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.DynamicColors
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.zip.ZipInputStream

class MainActivity : AppCompatActivity() {

    private lateinit var adapter: AddonAdapter
    private lateinit var emptyView: TextView
    private lateinit var btnSelect: MaterialButton
    private lateinit var btnImportSelected: MaterialButton
    private lateinit var btnAddFolder: View
    private lateinit var btnPickFile: View
    private val prefs by lazy { getSharedPreferences("folders", MODE_PRIVATE) }
    private val executor = Executors.newSingleThreadExecutor()
    private var selectionMode = false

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
        DynamicColors.applyToActivityIfAvailable(this)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        emptyView = findViewById(R.id.emptyView)
        val rv = findViewById<RecyclerView>(R.id.recycler)
        rv.layoutManager = LinearLayoutManager(this)

        adapter = AddonAdapter(
            onImport = { a -> importToMinecraft(a.uri) },
            onDelete = ::askDelete,
            onSelectionChanged = { n ->
                btnImportSelected.text = "Importa selezionati ($n)"
            }
        )
        rv.adapter = adapter

        btnAddFolder = findViewById(R.id.btnAddFolder)
        btnPickFile = findViewById(R.id.btnPickFile)
        btnSelect = findViewById(R.id.btnSelect)
        btnImportSelected = findViewById(R.id.btnImportSelected)
        btnImportSelected.visibility = View.GONE

        btnAddFolder.setOnClickListener { pickFolder.launch(null) }
        btnPickFile.setOnClickListener { pickFile.launch("*/*") }
        btnSelect.setOnClickListener { setSelectionMode(!selectionMode) }
        btnImportSelected.setOnClickListener { importSelected() }

        val search = findViewById<EditText>(R.id.searchInput)
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {
                adapter.filter(s?.toString() ?: "")
            }
            override fun afterTextChanged(s: Editable?) {}
        })
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onDestroy() {
        executor.shutdown()
        super.onDestroy()
    }

    private fun setSelectionMode(on: Boolean) {
        selectionMode = on
        adapter.selectionMode = on
        btnImportSelected.visibility = if (on) View.VISIBLE else View.GONE
        btnSelect.text = if (on) "Annulla" else "Seleziona"
    }

    private fun importSelected() {
        val uris = adapter.selected.toList()
        if (uris.isEmpty()) {
            Toast.makeText(this, "Nessun addon selezionato", Toast.LENGTH_SHORT).show()
            return
        }
        var sent = 0
        for (u in uris) {
            try { importToMinecraft(u); sent++ } catch (_: Exception) {}
        }
        setSelectionMode(false)
        Toast.makeText(this, "Inviati $sent/${uris.size} pack a Minecraft", Toast.LENGTH_LONG).show()
    }

    private fun refresh() {
        val uris = prefs.getStringSet("uris", emptySet()) ?: emptySet()
        val found = mutableListOf<Addon>()
        for (u in uris) {
            DocumentFile.fromTreeUri(this, Uri.parse(u))?.let { collect(it, 0, found) }
        }
        found.sortByDescending { it.date }

        val firstScan = !prefs.getBoolean("scanned_once", false)
        val prevKnown = prefs.getStringSet("known", emptySet()) ?: emptySet()
        val newKnown = prevKnown.toMutableSet()
        val marked = found.map {
            val key = "${it.name}|${it.size}|${it.date}"
            val isNew = !firstScan && !prevKnown.contains(key)
            newKnown.add(key)
            it.copy(isNew = isNew)
        }
        prefs.edit()
            .putStringSet("known", newKnown)
            .putBoolean("scanned_once", true)
            .apply()

        adapter.update(marked)
        emptyView.visibility = if (marked.isEmpty()) View.VISIBLE else View.GONE
        enrich(marked)
    }

    private fun collect(dir: DocumentFile, depth: Int, out: MutableList<Addon>) {
        if (depth > 4) return
        for (f in dir.listFiles()) {
            if (f.isDirectory) {
                collect(f, depth + 1, out)
            } else {
                val n = f.name ?: continue
                if (n.endsWith(".mcaddon", true) || n.endsWith(".mcpack", true)) {
                    out.add(Addon(n, f.uri, f.length(), f.lastModified()))
                }
            }
        }
    }

    private fun enrich(list: List<Addon>) {
        executor.execute {
            val out = list.map { a ->
                try {
                    val info = readPackInfo(a.uri)
                    a.copy(
                        packName = info.name,
                        version = info.version,
                        kind = info.kind,
                        iconPath = info.iconPath
                    )
                } catch (_: Exception) {
                    a
                }
            }
            runOnUiThread { adapter.update(out) }
        }
    }

    private data class PackInfo(
        val name: String?, val version: String?,
        val kind: String?, val iconPath: String?
    )

    private fun readPackInfo(uri: Uri): PackInfo {
        var manifestBytes: ByteArray? = null
        var manifestPrefix = ""
        val icons = HashMap<String, ByteArray>()

        contentResolver.openInputStream(uri)?.use { raw ->
            ZipInputStream(raw).use { zis ->
                var e = zis.nextEntry
                while (e != null) {
                    val n = e.name
                    when {
                        n.endsWith("manifest.json", true) && manifestBytes == null -> {
                            manifestBytes = zis.readBytes()
                            manifestPrefix = n.substringBeforeLast("manifest.json")
                                .trim('/')
                        }
                        n.endsWith("pack_icon.png", true) -> {
                            val p = n.substringBeforeLast("pack_icon.png").trim('/')
                            icons[p] = zis.readBytes()
                        }
                    }
                    zis.closeEntry()
                    e = zis.nextEntry
                }
            }
        } ?: return PackInfo(null, null, null, null)

        val m = manifestBytes ?: return PackInfo(null, null, null, null)
        val json = JSONObject(String(m, Charsets.UTF_8))
        val header = json.optJSONObject("header")

        val name = header?.optString("name")?.takeIf { it.isNotBlank() }
        val version = header?.optJSONArray("version")?.let { arr ->
            (0 until arr.length()).joinToString(".") { arr.get(it).toString() }
        }
        val kinds = mutableSetOf<String>()
        json.optJSONArray("modules")?.let { mods ->
            for (i in 0 until mods.length()) {
                when (mods.getJSONObject(i).optString("type")) {
                    "data" -> kinds.add("BP")
                    "resources" -> kinds.add("RP")
                }
            }
        }

        val iconBytes = icons[manifestPrefix] ?: icons[""] ?: icons.values.firstOrNull()
        var iconPath: String? = null
        if (iconBytes != null) {
            val f = File(cacheDir, "icon_${uri.toString().hashCode()}.png")
            f.writeBytes(iconBytes)
            iconPath = f.absolutePath
        }

        return PackInfo(name, version, kinds.sorted().joinToString("+").ifBlank { null }, iconPath)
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
            .setTitle("Eliminare ${a.packName ?: a.name}?")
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
