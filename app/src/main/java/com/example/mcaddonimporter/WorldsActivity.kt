package com.example.mcaddonimporter

import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.color.DynamicColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class WorldsActivity : AppCompatActivity() {

    private lateinit var adapter: WorldAdapter
    private lateinit var progress: LinearProgressIndicator
    private lateinit var emptyState: TextView
    private lateinit var worldCount: TextView
    private lateinit var mojangUri: Uri

    private val prefs by lazy { getSharedPreferences("folders", MODE_PRIVATE) }
    private var loadJob: Job? = null
    private var installedPacks: List<MojangWorlds.InstalledPack> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        DynamicColors.applyToActivityIfAvailable(this)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_worlds)

        val mc = prefs.getString("mc_folder", null)
        if (mc == null) {
            Toast.makeText(this, "Configura prima la cartella di Minecraft", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        mojangUri = Uri.parse(mc)

        progress = findViewById(R.id.progress)
        emptyState = findViewById(R.id.emptyState)
        worldCount = findViewById(R.id.worldCount)

        val rv = findViewById<RecyclerView>(R.id.recycler)
        rv.layoutManager = LinearLayoutManager(this)
        adapter = WorldAdapter(lifecycleScope) { world -> showWorldDialog(world) }
        rv.adapter = adapter

        findViewById<View>(R.id.btnBack).setOnClickListener { finish() }
        findViewById<View>(R.id.btnRefresh).setOnClickListener { refresh() }

        refresh()
    }

    private fun refresh() {
        loadJob?.cancel()
        loadJob = lifecycleScope.launch {
            progress.visibility = View.VISIBLE
            val worlds = withContext(Dispatchers.IO) {
                MojangWorlds.loadWorlds(this@WorldsActivity, mojangUri)
            }
            installedPacks = withContext(Dispatchers.IO) {
                MojangWorlds.loadInstalledPacks(this@WorldsActivity, mojangUri)
            }
            adapter.submitList(worlds)
            worldCount.text = "${worlds.size} mondi · ${installedPacks.size} pack installati"
            emptyState.visibility = if (worlds.isEmpty()) View.VISIBLE else View.GONE
            progress.visibility = View.GONE
        }
    }

    private fun showWorldDialog(world: MojangWorlds.World) {
        lifecycleScope.launch {
            val active = withContext(Dispatchers.IO) {
                MojangWorlds.readActive(this@WorldsActivity, mojangUri, world.folderName)
            }
            val packs = installedPacks
            if (packs.isEmpty()) {
                toast("Nessun pack installato nella cartella di Minecraft")
                return@launch
            }

            val labels = packs.map {
                "${it.name} · ${it.kind.label} v${it.version.joinToString(".")}"
            }.toTypedArray()
            val activeIds = (active.bp + active.rp).map { it.uuid }.toSet()
            val checked = BooleanArray(packs.size) { activeIds.contains(packs[it].uuid) }

            MaterialAlertDialogBuilder(this@WorldsActivity)
                .setTitle(world.name)
                .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                    checked[which] = isChecked
                }
                .setPositiveButton("Salva") { _, _ ->
                    saveWorldPacks(world, active, packs, checked)
                }
                .setNeutralButton("Disattiva tutti") { _, _ ->
                    deactivateAll(world)
                }
                .setNegativeButton("Annulla", null)
                .show()
        }
    }

    private fun saveWorldPacks(
        world: MojangWorlds.World,
        active: MojangWorlds.ActivePacks,
        packs: List<MojangWorlds.InstalledPack>,
        checked: BooleanArray
    ) {
        val selected = packs.filterIndexed { i, _ -> checked[i] }
        val selectedIds = selected.map { it.uuid }.toSet()
        val installedById = packs.associateBy { it.uuid }

        val bpKnown = packs.filter { it.kind == MojangWorlds.PackKind.BP }.map { it.uuid }.toSet()
        val rpKnown = packs.filter { it.kind == MojangWorlds.PackKind.RP }.map { it.uuid }.toSet()

        val bp = mergeSelected(
            existing = active.bp,
            selected = selected.filter { it.kind == MojangWorlds.PackKind.BP },
            knownIds = bpKnown,
            selectedIds = selectedIds,
            installedById = installedById
        )
        val rp = mergeSelected(
            existing = active.rp,
            selected = selected.filter { it.kind == MojangWorlds.PackKind.RP },
            knownIds = rpKnown,
            selectedIds = selectedIds,
            installedById = installedById
        )

        lifecycleScope.launch {
            progress.visibility = View.VISIBLE
            val ok = withContext(Dispatchers.IO) {
                MojangWorlds.writeActive(this@WorldsActivity, mojangUri, world.folderName, bp, rp)
            }
            progress.visibility = View.GONE
            toast(if (ok) "Pack salvati in ${world.name}" else "Errore nel salvataggio", long = !ok)
            refresh()
        }
    }

    private fun deactivateAll(world: MojangWorlds.World) {
        lifecycleScope.launch {
            progress.visibility = View.VISIBLE
            val ok = withContext(Dispatchers.IO) {
                MojangWorlds.writeActive(
                    this@WorldsActivity,
                    mojangUri,
                    world.folderName,
                    emptyList(),
                    emptyList()
                )
            }
            progress.visibility = View.GONE
            toast(if (ok) "Pack disattivati in ${world.name}" else "Errore nel salvataggio", long = !ok)
            refresh()
        }
    }

    private fun mergeSelected(
        existing: List<MojangWorlds.ActiveRef>,
        selected: List<MojangWorlds.InstalledPack>,
        knownIds: Set<String>,
        selectedIds: Set<String>,
        installedById: Map<String, MojangWorlds.InstalledPack>
    ): List<MojangWorlds.ActiveRef> {
        val existingIds = existing.map { it.uuid }.toSet()
        val kept = existing
            .filter { selectedIds.contains(it.uuid) || !knownIds.contains(it.uuid) }
            .map { ref -> installedById[ref.uuid]?.toRef() ?: ref }
        val added = selected
            .filter { !existingIds.contains(it.uuid) }
            .map { it.toRef() }
        return kept + added
    }

    private fun toast(msg: String, long: Boolean = false) =
        Toast.makeText(this, msg, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
}
