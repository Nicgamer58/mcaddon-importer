package com.example.mcaddonimporter

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Button
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import java.io.File

class MainActivity : AppCompatActivity() {

    private val pickFile = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        uri?.let { importToMinecraft(it) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val btn = Button(this).apply { text = "Seleziona file .mcaddon" }
        btn.setOnClickListener { pickFile.launch("*/*") }
        setContentView(btn)

        intent?.data?.let { importToMinecraft(it) }
    }

    private fun importToMinecraft(source: Uri) {
        try {
            val local = File(cacheDir, "import.mcaddon")
            contentResolver.openInputStream(source)?.use { input ->
                local.outputStream().use { input.copyTo(it) }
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
}
