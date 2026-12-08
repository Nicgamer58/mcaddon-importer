package com.example.mcaddonimporter

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.EditText
import android.widget.PopupMenu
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
import com.google.android.material.chip.ChipGroup
import com.google.android.material.color.DynamicColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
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
    private lateinit var headerNormal: View
    private lateinit var headerSelection: View
    private lateinit var packCount: TextView
    private lateinit var selectionTitle: TextView
    private lateinit var progress: LinearProgressIndicator
    private lateinit var searchInput: EditText
    private lateinit var btnClearSearch: View
    private lateinit var chipGroup: ChipGroup
    private lateinit var emptyState: View
    private lateinit var emptyTitle: TextView
    private lateinit var emptySubtitle: TextView
    private lateinit var btnEmptyAddFolder: View
    private lateinit var btnEmptyPickFile: View
    private lateinit var bottomNormal: View
    private lateinit var bottomSelection: View
    private lateinit var btnImportSelected: MaterialButton

    private val prefs by lazy { getSharedPreferences("folders", MODE_PRIVATE) }
    private val ioPool = Dispatchers.IO.limitedParallelism(4)
    private var scanJob: Job? = null
    private var selectionMode = false

    private val infoCache = HashMap<String, PackInfoReader.PackInfo>()

    private val importQueue = ArrayDeque<Addon>()
    private var queueTotal = 0
    private var queueSent = 0

    private val pickFile = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        uri ?: return@registerForActivityResult
        val name = displayNameOf(uri) ?: "addon.mcaddon"
        startImport(listOf(Addon(name, uri, 0L, 0L)))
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
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) { }
        }
        val set = prefs.getStringSet("uris", mutableSetOf())!!.toMutableSet()
        set.add(uri.toString())
        prefs.edit().putStringSet("uris", set).apply()
        refresh()
    }

    private val pickMcFolder = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        uri ?: return@registerForActivityResult
        try {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        } catch (_: SecurityException) {
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) { }
        }
        lifecycleScope.launch {
            val valid = withContext(Dispatchers.IO) {
                try {
                    val tree = DocumentFile.fromTreeUri(this@MainActivity, uri)
                    tree != null && tree.exists() && looksLikeMojang(tree)
                } catch (_: Exception) {
                    false
                }
            }
            if (valid) {
                prefs.edit().putString("mc_folder", uri.toString()).apply()
                toast("Cartella di Minecraft configurata ✓")
            } else {
                toast("Seleziona la cartella com.mojang (contiene behavior_packs e resource_packs)", long = true)
            }
        }
    }

    private val importLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { importNextInQueue() }

    override fun onCreate(savedInstanceState: Bundle?) {
        DynamicColors.applyToActivityIfAvailable(this)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        headerNormal = findViewById(R.id.headerNormal)
        headerSelection = findViewById(R.id.headerSelection)
        packCount = findViewById(R.id.packCount)
        selectionTitle = findViewById(R.id.selectionTitle)
        progress = findViewById(R.id.progress)
        searchInput = findViewById(R.id.searchInput)
        btnClearSearch = findViewById(R.id.btnClearSearch)
        chipGroup = findViewById(R.id.chipGroup)
        emptyState = findViewById(R.id.emptyState)
        emptyTitle = findViewById(R.id.emptyTitle)
        emptySubtitle = findViewById(R.id.emptySubtitle)
        btnEmptyAddFolder = findViewById(R.id.btnEmptyAddFolder)
        btnEmptyPickFile = findViewById(R.id.btnEmptyPickFile)
        bottomNormal = findViewById(R.id.bottomNormal)
        bottomSelection = findViewById(R.id.bottomSelection)
        btnImportSelected = findViewById(R.id.btnImportSelected)

        val rv = findViewById<RecyclerView>(R.id.recycler)
        rv.layoutManager = LinearLayoutManager(this)
        adapter = AddonAdapter(
            scope = lifecycleScope,
            onImport = { a -> startImport(listOf(a)) },
            onDelete = ::askDelete,
            onSelectionChanged = { n -> updateSelectionUi(n) }
        )
        rv.adapter = adapter

        findViewById<View>(R.id.btnRefresh).setOnClickListener { refresh() }
        findViewById<View>(R.id.btnMore).setOnClickListener { showOverflowMenu(it) }
        findViewById<View>(R.id.btnCloseSelection).setOnClickListener { setSelectionMode(false) }
        findViewById<View>(R.id.btnCancelSelection).setOnClickListener { setSelectionMode(false) }
        findViewById<View>(R.id.btnSelectAll).setOnClickListener { adapter.toggleSelectAllShown() }
        findViewById<View>(R.id.btnAddFolder).setOnClickListener { pickFolder.launch(null) }
        findViewById<View>(R.id.btnPickFile).setOnClickListener { pickFile.launch("*/*") }
        findViewById<View>(R.id.btnSelect).setOnClickListener { setSelectionMode(true) }
        btnEmptyAddFolder.setOnClickListener { pickFolder.launch(null) }
        btnEmptyPickFile.setOnClickListener { pickFile.launch("*/*") }
        btnImportSelected.setOnClickListener { importSelected() }
        btnClearSearch.setOnClickListener { searchInput.setText("") }

        chipGroup.setOnCheckedStateChangeListener { _, ids ->
            adapter.kindFilter = when (ids.firstOrNull()) {
                R.id.chipBP -> AddonAdapter.KindFilter.BP
                R.id.chipRP -> AddonAdapter.KindFilter.RP
                R.id.chipNew -> AddonAdapter.KindFilter.NEW
                else -> AddonAdapter.KindFilter.ALL
            }
            updateEmptyState()
        }

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                adapter.filter(s?.toString() ?: "")
                btnClearSearch.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE
                updateEmptyState()
            }
        })

        lifecycleScope.launch(Dispatchers.IO) { MinecraftImporter.cleanupCache(this@MainActivity) }
        handleIncomingIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        if (importQueue.isEmpty()) refresh()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(i: Intent?) {
        if (i?.action != Intent.ACTION_VIEW) return
        val uri = i.data ?: return
        val name = displayNameOf(uri) ?: "addon.mcaddon"
        startImport(listOf(Addon(name, uri, 0L, 0L)))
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
        headerNormal.visibility = if (on) View.GONE else View.VISIBLE
        headerSelection.visibility = if (on) View.VISIBLE else View.GONE
        bottomNormal.visibility = if (on) View.GONE else View.VISIBLE
        bottomSelection.visibility = if (on) View.VISIBLE else View.GONE
        if (on) updateSelectionUi(adapter.selected.size)
    }

    private fun updateSelectionUi(n: Int) {
        selectionTitle.text = "$n selezionati"
        btnImportSelected.text = if (n == 1) "Importa 1 pack" else "Importa $n pack"
        btnImportSelected.isEnabled = n > 0
    }

    private fun importSelected() {
        val addons = adapter.selectedAddons()
        if (addons.isEmpty()) {
            toast("Nessun addon selezionato")
            return
        }
        setSelectionMode(false)
        startImport(addons)
    }

    private fun startImport(addons: List<Addon>) {
        if (addons.isEmpty()) {
            toast("Nessun addon selezionato")
            return
        }
        if (prefs.getString("mc_folder", null) == null) {
            queueImport(addons)
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Come vuoi importare?")
            .setMessage("${addons.size} pack · la cartella di Minecraft è configurata")
            .setItems(arrayOf("Invia a Minecraft", "Installa direttamente (veloce)")) { _, which ->
                if (which == 0) queueImport(addons) else directInstall(addons)
            }
            .setNegativeButton("Annulla", null)
            .show()
    }

    private fun directInstall(addons: List<Addon>) {
        val mcUri = prefs.getString("mc_folder", null)?.let { Uri.parse(it) }
        if (mcUri == null) {
            queueImport(addons)
            return
        }
        val worlds = addons.filter { it.name.endsWith(".mcworld", true) }
        val packs = addons.filter { !it.name.endsWith(".mcworld", true) }
        if (packs.isEmpty()) {
            queueImport(addons)
            return
        }

        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle("Installazione diretta")
            .setMessage("Preparazione…")
            .setCancelable(false)
            .show()

        lifecycleScope.launch {
            var ok = 0
            val errors = mutableListOf<String>()
            try {
                packs.forEachIndexed { i, a ->
                    dialog.setMessage("${i + 1}/${packs.size} · ${a.packName ?: a.name}")
                    val res = DirectInstaller.install(this@MainActivity, a.uri, a.name, mcUri) { msg ->
                        dialog.setMessage(msg)
                    }
                    if (res.success) ok++ else errors.add("${a.name}: ${res.message}")
                }
            } finally {
                if (!isFinishing && !isDestroyed) dialog.dismiss()
            }
            if (errors.isEmpty()) {
                toast("Installati $ok pack ✓", long = true)
            } else {
                MaterialAlertDialogBuilder(this@MainActivity)
                    .setTitle("Installati $ok/${packs.size} pack")
                    .setMessage(errors.joinToString("\n"))
                    .setPositiveButton("OK", null)
                    .show()
            }
            refresh()
            if (worlds.isNotEmpty()) {
                toast("Apro i mondi in Minecraft…")
                queueImport(worlds)
            }
        }
    }

    private fun queueImport(addons: List<Addon>) {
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
            progress.visibility = View.VISIBLE
            val marked = withContext(Dispatchers.IO) {
                val uris = prefs.getStringSet("uris", emptySet()) ?: emptySet()
                val found = mutableListOf<Addon>()
                for (u in uris) {
                    val tree = DocumentFile.fromTreeUri(this@MainActivity, Uri.parse(u)) ?: continue
                    collect(tree, 0, found)
                }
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
            val sorted = sortList(marked)
            adapter.update(sorted)
            packCount.text = "${sorted.size} pack · ${sorted.count { it.isNew }} nuovi"
            updateEmptyState()

            val enriched = withContext(ioPool) {
                sorted.map { a ->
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
            adapter.update(sortList(enriched))
            updateEmptyState()
            progress.visibility = View.GONE
        }
    }

    private fun sortList(list: List<Addon>): List<Addon> =
        when (prefs.getString("sort", "date")) {
            "name" -> list.sortedBy { (it.packName ?: it.name).lowercase() }
            "size" -> list.sortedByDescending { it.size }
            else -> list.sortedByDescending { it.date }
        }

    private fun updateEmptyState() {
        val empty = adapter.shownCount == 0
        emptyState.visibility = if (empty) View.VISIBLE else View.GONE
        if (empty) {
            val filtering = adapter.filtersActive
            emptyTitle.text = if (filtering) "Nessun risultato" else "Nessun pack trovato"
            emptySubtitle.text = if (filtering) "Prova a cambiare filtri o ricerca"
            else "Aggiungi la cartella Download per trovare i tuoi .mcaddon"
            btnEmptyAddFolder.visibility = if (filtering) View.GONE else View.VISIBLE
            btnEmptyPickFile.visibility = if (filtering) View.GONE else View.VISIBLE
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

    private fun showOverflowMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menuInflater.inflate(R.menu.menu_main, popup.menu)
        val sortItem = when (prefs.getString("sort", "date")) {
            "name" -> R.id.sortName
            "size" -> R.id.sortSize
            else -> R.id.sortDate
        }
        popup.menu.findItem(sortItem).isChecked = true
        popup.menu.findItem(R.id.actionMcFolder).title =
            if (prefs.contains("mc_folder")) "Cambia cartella di Minecraft…" else "Cartella di Minecraft…"
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.sortDate, R.id.sortName, R.id.sortSize -> {
                    val mode = when (item.itemId) {
                        R.id.sortName -> "name"
                        R.id.sortSize -> "size"
                        else -> "date"
                    }
                    prefs.edit().putString("sort", mode).apply()
                    refresh()
                    true
                }
                R.id.actionMcFolder -> {
                    pickMcFolder.launch(null)
                    true
                }
                else -> false
            }
        }
        popup.show()
    }

    private fun looksLikeMojang(tree: DocumentFile): Boolean {
        if (tree.name.equals("com.mojang", true)) return true
        val names = tree.listFiles().mapNotNull { it.name }
        return names.contains("behavior_packs") ||
                names.contains("resource_packs") ||
                names.contains("minecraftWorlds")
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
