package com.example.mcaddonimporter

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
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
import androidx.core.content.FileProvider
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialog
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
import java.io.File
import java.util.UUID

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
        takePersistable(uri)
        val set = prefs.getStringSet("uris", mutableSetOf())!!.toMutableSet()
        set.add(uri.toString())
        prefs.edit().putStringSet("uris", set).apply()
        refresh()
    }

    private val pickMcFolder = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        uri ?: return@registerForActivityResult
        takePersistable(uri)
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
                refresh()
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
            onDetails = ::showDetails,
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

        lifecycleScope.launch(Dispatchers.IO) {
            MinecraftImporter.cleanupCache(this@MainActivity)
            val cutoff = System.currentTimeMillis() - 24L * 60 * 60 * 1000
            File(cacheDir, "share").listFiles()?.forEach {
                if (it.lastModified() < cutoff) it.delete()
            }
        }

        handleIncomingIntent(intent)
        UpdatePrompt.check(this, prefs, manual = false)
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

    private fun takePersistable(uri: Uri) {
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
    }

    private fun releasePersistable(uriString: String) {
        val uri = Uri.parse(uriString)
        try {
            contentResolver.releasePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        } catch (_: SecurityException) {
            try {
                contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) { }
        }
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

            val mcUri = prefs.getString("mc_folder", null)?.let { Uri.parse(it) }
            val installedIds = if (mcUri != null) {
                withContext(Dispatchers.IO) { loadInstalledUuids(mcUri) }
            } else {
                emptySet<String>()
            }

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
                        if (info == null) {
                            a
                        } else {
                            val installed = info.manifests.isNotEmpty() &&
                                    info.manifests.all { m -> m.uuid?.let { installedIds.contains(it) } == true }
                            a.copy(
                                packName = info.name,
                                version = info.version,
                                kind = info.kind,
                                iconPath = info.iconPath,
                                manifests = info.manifests,
                                installed = installed
                            )
                        }
                    }
                }.awaitAll()
            }
            adapter.update(sortList(enriched))
            updateEmptyState()
            progress.visibility = View.GONE
        }
    }

    private fun loadInstalledUuids(mojangUri: Uri): Set<String> {
        return try {
            val tree = DocumentFile.fromTreeUri(this, mojangUri) ?: return emptySet()
            val ids = mutableSetOf<String>()
            for (folder in listOf("behavior_packs", "resource_packs", "skin_packs")) {
                tree.findFile(folder)?.listFiles()?.forEach {
                    if (it.isDirectory) it.name?.let(ids::add)
                }
            }
            ids
        } catch (_: Exception) {
            emptySet()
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
        popup.menu.findItem(R.id.actionRemoveMcFolder).isVisible = prefs.contains("mc_folder")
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
                R.id.actionWorlds -> {
                    startActivity(Intent(this, WorldsActivity::class.java))
                    true
                }
                R.id.actionManageFolders -> {
                    showManageFoldersDialog()
                    true
                }
                R.id.actionMcFolder -> {
                    pickMcFolder.launch(null)
                    true
                }
                R.id.actionRemoveMcFolder -> {
                    removeMcFolder()
                    true
                }
                R.id.actionCheckUpdate -> {
                    UpdatePrompt.check(this, prefs, manual = true)
                    true
                }
                else -> false
            }
        }
        popup.show()
    }

    private fun showManageFoldersDialog() {
        lifecycleScope.launch {
            val folders = withContext(Dispatchers.IO) {
                val uris = prefs.getStringSet("uris", emptySet()) ?: emptySet()
                uris.mapNotNull { u ->
                    val uri = Uri.parse(u)
                    val name = try {
                        DocumentFile.fromTreeUri(this@MainActivity, uri)?.name
                    } catch (_: Exception) {
                        null
                    } ?: uri.lastPathSegment ?: u
                    u to name
                }
            }
            if (folders.isEmpty()) {
                toast("Nessuna cartella scansionata")
                return@launch
            }
            MaterialAlertDialogBuilder(this@MainActivity)
                .setTitle("Cartelle scansionate")
                .setMessage("Tocca una cartella per rimuoverla dalla scansione.")
                .setItems(folders.map { it.second }.toTypedArray()) { _, which ->
                    confirmRemoveFolder(folders[which].first, folders[which].second)
                }
                .setNegativeButton("Chiudi", null)
                .show()
        }
    }

    private fun confirmRemoveFolder(uriString: String, name: String) {
        MaterialAlertDialogBuilder(this)
            .setTitle("Rimuovere $name?")
            .setMessage("I file non verranno eliminati; la cartella non sarà più scansionata.")
            .setPositiveButton("Rimuovi") { _, _ ->
                val set = prefs.getStringSet("uris", emptySet())!!.toMutableSet()
                set.remove(uriString)
                prefs.edit().putStringSet("uris", set).apply()
                releasePersistable(uriString)
                refresh()
            }
            .setNegativeButton("Annulla", null)
            .show()
    }

    private fun removeMcFolder() {
        val uriString = prefs.getString("mc_folder", null)
        prefs.edit().remove("mc_folder").apply()
        if (uriString != null) releasePersistable(uriString)
        toast("Cartella di Minecraft rimossa")
        refresh()
    }

    private fun looksLikeMojang(tree: DocumentFile): Boolean {
        if (tree.name.equals("com.mojang", true)) return true
        val names = tree.listFiles().mapNotNull { it.name }
        return names.contains("behavior_packs") ||
                names.contains("resource_packs") ||
                names.contains("minecraftWorlds")
    }

    private fun showDetails(a: Addon) {
        val dialog = BottomSheetDialog(this)
        val view = layoutInflater.inflate(R.layout.dialog_addon_details, null)

        val name = view.findViewById<TextView>(R.id.detailName)
        val info = view.findViewById<TextView>(R.id.detailInfo)
        val status = view.findViewById<TextView>(R.id.detailStatus)
        val description = view.findViewById<TextView>(R.id.detailDescription)
        val uuidView = view.findViewById<TextView>(R.id.detailUuid)
        val btnImport = view.findViewById<MaterialButton>(R.id.btnDetailImport)
        val btnShare = view.findViewById<MaterialButton>(R.id.btnDetailShare)
        val btnCopyUuid = view.findViewById<MaterialButton>(R.id.btnDetailCopyUuid)
        val btnDelete = view.findViewById<MaterialButton>(R.id.btnDetailDelete)

        name.text = a.packName ?: a.name

        val parts = mutableListOf<String>()
        a.version?.let { parts.add("v$it") }
        a.kind?.let { parts.add(it) }
        parts.add(String.format(java.util.Locale.getDefault(), "%.2f MB", a.size / (1024.0 * 1024.0)))
        if (a.date > 0) {
            parts.add(android.text.format.DateFormat.format("d MMM yyyy", a.date).toString())
        }
        info.text = parts.joinToString("  ·  ")

        val mcConfigured = prefs.getString("mc_folder", null) != null
        status.text = when {
            a.manifests.isEmpty() -> "Nessun manifest letto"
            !mcConfigured -> "Cartella di Minecraft non configurata"
            a.installed -> "Installato in Minecraft"
            else -> "Non installato in Minecraft"
        }

        val desc = a.manifests.firstNotNullOfOrNull { it.description }
        if (desc == null || desc.isBlank()) {
            description.visibility = View.GONE
        } else {
            description.visibility = View.VISIBLE
            description.text = desc
        }

        val uuids = a.manifests.mapNotNull { it.uuid }.distinct()
        if (uuids.isEmpty()) {
            uuidView.visibility = View.GONE
            btnCopyUuid.isEnabled = false
        } else {
            uuidView.visibility = View.VISIBLE
            uuidView.text = uuids.joinToString("\n")
            btnCopyUuid.isEnabled = true
        }

        btnImport.setOnClickListener {
            dialog.dismiss()
            startImport(listOf(a))
        }
        btnShare.setOnClickListener { shareAddon(a) }
        btnCopyUuid.setOnClickListener {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("UUID", uuids.joinToString("\n")))
            toast("UUID copiato")
        }
        btnDelete.setOnClickListener {
            dialog.dismiss()
            askDelete(a)
        }

        dialog.setContentView(view)
        dialog.show()
    }

    private fun shareAddon(a: Addon) {
        lifecycleScope.launch {
            val chooser = withContext(Dispatchers.IO) {
                try {
                    val dir = File(cacheDir, "share").apply { mkdirs() }
                    val ext = when {
                        a.name.endsWith(".mcpack", true) -> ".mcpack"
                        a.name.endsWith(".mcworld", true) -> ".mcworld"
                        a.name.endsWith(".mctemplate", true) -> ".mctemplate"
                        else -> ".mcaddon"
                    }
                    val safe = (a.packName ?: a.name)
                        .substringBeforeLast('.')
                        .replace(Regex("[^A-Za-z0-9._-]"), "_")
                        .take(50)
                        .ifBlank { "addon" }
                    val file = File(dir, "${UUID.randomUUID()}_$safe$ext")
                    contentResolver.openInputStream(a.uri)?.use { input ->
                        file.outputStream().use { input.copyTo(it) }
                    } ?: return@withContext null

                    val contentUri = FileProvider.getUriForFile(
                        this@MainActivity,
                        "$packageName.fileprovider",
                        file
                    )
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "application/octet-stream"
                        putExtra(Intent.EXTRA_STREAM, contentUri)
                        putExtra(Intent.EXTRA_SUBJECT, a.packName ?: a.name)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        clipData = ClipData.newRawUri("pack", contentUri)
                    }
                    Intent.createChooser(intent, "Condividi pack")
                } catch (_: Exception) {
                    null
                }
            }
            if (chooser != null) startActivity(chooser)
            else toast("Impossibile condividere il file", long = true)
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
