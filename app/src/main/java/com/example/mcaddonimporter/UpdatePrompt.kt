package com.example.mcaddonimporter

import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch

object UpdatePrompt {

    private const val KEY_LAST = "last_update_check"
    private const val INTERVAL = 24L * 60 * 60 * 1000

    fun check(activity: AppCompatActivity, prefs: SharedPreferences, manual: Boolean) {
        if (!manual) {
            val last = prefs.getLong(KEY_LAST, 0L)
            if (System.currentTimeMillis() - last < INTERVAL) return
        }
        prefs.edit().putLong(KEY_LAST, System.currentTimeMillis()).apply()

        activity.lifecycleScope.launch {
            val update = UpdateChecker.check(BuildConfig.VERSION_NAME)
            if (activity.isFinishing || activity.isDestroyed) return@launch

            if (update == null) {
                if (manual) {
                    Toast.makeText(activity, "Nessun aggiornamento disponibile", Toast.LENGTH_SHORT).show()
                }
                return@launch
            }

            MaterialAlertDialogBuilder(activity)
                .setTitle("Aggiornamento ${update.version}")
                .setMessage(update.notes?.take(700) ?: "È disponibile una nuova versione di MCAddon Importer.")
                .setPositiveButton("Scarica") { _, _ ->
                    try {
                        activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(update.url)))
                    } catch (_: Exception) {
                        Toast.makeText(activity, "Impossibile aprire il link", Toast.LENGTH_LONG).show()
                    }
                }
                .setNegativeButton("Più tardi", null)
                .show()
        }
    }
}
