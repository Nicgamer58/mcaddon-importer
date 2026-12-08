package com.example.mcaddonimporter

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.DynamicColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalCoroutinesApi::class)
class MainActivity : AppCompatActivity() {

    private lateinit var adapter: AddonAdapter
    private lateinit var emptyView: TextView
    private lateinit var btnSelect: MaterialButton
    private lateinit var btnImportSelected: MaterialButton
    private lateinit var btnAddFolder: View
    private lateinit var btnPickFile: View

    private val prefs by lazy { getSharedPreferences("folders", MODE_PRIVATE) }
    private val ioPool = Dispatchers.IO.limitedParallelism(4)
    private var scanJob: Job? = null
    private var selectionMode = false

    // Cache delle info già lette: evita di riaprire gli ZIP a ogni onResume
    private val infoCache = HashMap<String, PackInfoReader.PackInfo>()

    // Coda: i pack selezionati vengono inviati a Minecraft uno alla volta
    private val importQueue = ArrayDeque<Addon>()
    private var queueTotal = 0
    private var queueSent = 0

    private val pickFile = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        uri ?: return@registerForActivityResult
        val name = displayNameOf(uri) ?: "addon.mcaddon"
        importAddons(listOf(Addon(name, uri, 0L, 0L)))
    }

    private val pickFolder = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        uri ?: return@registerForActivityResult
        try {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        } catch (_: SecurityException) {
            // Alcuni provider concedono solo lettura: la scansione funziona comunque
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) { }
        }
        val set = prefs.getStringSet("uris", mutableSetOf())!!.toMutableSet()
        set.add(uri.toString())
        prefs.edit().putStringSet("uris", set).apply()
        refresh()
    }

    // Quando l'utente torna da Minecraft, invia il pack successivo della coda
    private val importLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { importNextInQueue() }

    override fun onCreate(savedInstanceState: Bundle?) {
        DynamicColors.applyToActivityIfAvailable(this)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        emptyView = findViewById(R.id.emptyView)
        val rv = findViewById<RecyclerView>(R.id.recycler)
        rv.layoutManager = LinearLayoutManager(this)

        adapter = AddonAdapter(
            scope = lifecycleScope,
            onImport = { a -> importAddons(listOf(a)) },
            onDelete = ::askDelete,
            onSelectionChanged = { n -> btnImportSelected.text = "Importa selezionati ($n)" }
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

        lifecycleScope.launch(Dispatchers.IO) { MinecraftImporter.cleanupCache(this@MainActivity) }
        handleIncomingIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        // Durante l'import multiplo la coda gestisce già il flusso: niente rescansione
        if (importQueue.isEmpty()) refresh()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    // Gestione dei file .mcaddon/.mcpack aperti da file manager ("Apri con...")
    private fun handleIncomingIntent(i: Intent?) {
        if (i?.action != Intent.ACTION_VIEW) return
        val uri = i.data ?: return
        val name = displayNameOf(uri) ?: "addon.mcaddon"
        importAddons(listOf(Addon(name, uri, 0L, 0L)))
    }

    private fun displayNameOf(uri: Uri): String? = try {
        contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) c.getString(idx) else null
        }
    } catch (_: Exception) {
        null
    }

    private fun setSelectionMode(on: Boolean) {
        selectionMode = on
        adapter.selectionMode = on
        btnImportSelected.visibility = if (on) View.VISIBLE else View.GONE
        btnSelect.text = if (on) "Annulla" else "Seleziona"
    }

    private fun importSelected() {
        val addons = adapter.selectedAddons()
        if (addons.isEmpty()) {
            toast("Nessun addon selezionato")
            return
        }
        setSelectionMode(false)
        importAddons(addons)
    }

    private fun importAddons(addons: List<Addon>) {
        if (addons.isEmpty()) {
            toast("Nessun addon selezionato")
            return
        }
        importQueue.clear()
        importQueue.addAll(addons)
        queueTotal = addons.size
        queueSent = 0
        importNextInQueue()
    }

    private fun importNextInQueue() {
        val a = importQueue.removeFirstOrNull()
        if (a == null) {
            if (queueTotal > 1) {
                toast("Importazione completata: $queueSent/$queueTotal pack inviati", long = true)
                refresh()
            }
            queueTotal = 0
            queueSent = 0
            return
        }
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                MinecraftImporter.prepare(this@MainActivity, a.uri, a.name)
            }
            when (result) {
                is MinecraftImporter.PrepareResult.Ready -> {
                    queueSent++
                    if (result.targetPackage == MinecraftImporter.PACKAGE_PREVIEW) {
                        toast("Apertura in Minecraft Preview…")
                    }
                    if (importQueue.isNotEmpty()) {
                        toast("Pack $queueSent/$queueTotal inviato • torna qui per il successivo", long = true)
                    }
                    try {
                        importLauncher.launch(result.intent)
                    } catch (_: Exception) {
                        toast("Minecraft non installato", long = true)
                        importQueue.clear()
                    }
                }
                MinecraftImporter.PrepareResult.MinecraftNotFound -> {
                    toast("Minecraft non installato (né versione normale né Preview)", long = true)
                    importQueue.clear()
                }
                MinecraftImporter.PrepareResult.ReadError -> {
                    toast("Impossibile leggere ${a.name}")
                    importNextInQueue()
                }
                is MinecraftImporter.PrepareResult.Error -> {
                    toast("Errore: ${result.message}", long = true)
                    importNextInQueue()
                }
            }
        }
    }

    private fun refresh() {
        scanJob?.cancel()
        scanJob = lifecycleScope.launch {
            // Scansione SAF su thread IO: niente più lag sul main thread
            val marked = withContext(Dispatchers.IO) {
                val uris = prefs.getStringSet("uris", emptySet()) ?: emptySet()
                val found = mutableListOf<Addon>()
                for (u in uris) {
                    val tree = DocumentFile.fromTreeUri(this@MainActivity, Uri.parse(u)) ?: continue
                    collect(tree, 0, found)
                }
                found.sortByDescending { it.date }

                val firstScan = !prefs.getBoolean("scanned_once", false)
                val prevKnown = prefs.getStringSet("known", emptySet()) ?: emptySet()
                val newKnown = prevKnown.toMutableSet()
                val result = found.map {
                    val key = "${it.name}|${it.size}|${it.date}"
                    val isNew = !firstScan && !prevKnown.contains(key)
                    newKnown.add(key)
                    it.copy(isNew = isNew)
                }
                prefs.edit()
                    .putStringSet("known", newKnown)
                    .putBoolean("scanned_once", true)
                    .apply()
                result
            }
            adapter.update(marked)
            emptyView.visibility = if (marked.isEmpty()) View.VISIBLE else View.GONE

            // Arricchimento in parallelo (max 4 stream contemporanei), con cache
            val enriched = withContext(ioPool) {
                marked.map { a ->
                    async {
                        val key = "${a.name}|${a.size}|${a.date}"
                        val info = infoCache[key] ?: try {
                            PackInfoReader.read(this@MainActivity, a.uri)
                                .also { infoCache[key] = it }
                        } catch (_: Exception) {
                            null
                        }
                        if (info == null) a else a.copy(
                            packName = info.name,
                            version = info.version,
                            kind = info.kind,
                            iconPath = info.iconPath
                        )
                    }
                }.awaitAll()
            }
            adapter.update(enriched)
        }
    }

    private fun collect(dir: DocumentFile, depth: Int, out: MutableList<Addon>) {
        if (depth > 4) return
        for (f in dir.listFiles()) {
            if (f.isDirectory) {
                collect(f, depth + 1, out)
            } else {
                val n = f.name ?: continue
                if (n.endsWith(".mcaddon", true) ||
                    n.endsWith(".mcpack", true) ||
                    n.endsWith(".mcworld", true)
                ) {
                    out.add(Addon(n, f.uri, f.length(), f.lastModified()))
                }
            }
        }
    }

    private fun askDelete(a: Addon) {
        AlertDialog.Builder(this)
            .setTitle("Eliminare ${a.packName ?: a.name}?")
            .setMessage("Il file verrà rimosso dalla memoria.")
            .setPositiveButton("Elimina") { _, _ ->
                val ok = try {
                    DocumentFile.fromSingleUri(this, a.uri)?.delete() ?: false
                } catch (_: Exception) {
                    false
                }
                if (ok) {
                    toast("Eliminato")
                    refresh()
                } else {
                    toast("Eliminazione non riuscita", long = true)
                }
            }
            .setNegativeButton("Annulla", null)
            .show()
    }

    private fun toast(msg: String, long: Boolean = false) =
        Toast.makeText(this, msg, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
}
