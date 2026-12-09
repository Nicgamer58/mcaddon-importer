# MCAddon Importer

App Android (Kotlin + Material 3) per trovare, importare e gestire add-on di **Minecraft Bedrock**:
`.mcaddon`, `.mcpack`, `.mcworld`.

## Funzioni

- Scansione delle cartelle scelte tramite SAF, con permessi persistiti
- Ricerca, filtri **BP / RP / Nuovi**, ordinamento per data/nome/dimensione
- Nome, versione, tipo e icona letti dal `manifest.json` dentro lo ZIP
- Import singolo o multiplo verso **Minecraft** e **Minecraft Preview**
- **Installazione diretta** in `games/com.mojang` (con *Archiviazione esterna* attiva):
  estrazione in `behavior_packs/<uuid>` / `resource_packs/<uuid>` e rimozione dei file obsoleti
- Badge **INSTALLATO**, dettagli pack, condivisione, copia UUID
- **Mondi**: elenco con nome e icona, attivazione/disattivazione dei pack per singolo mondo
- Controllo aggiornamenti dalle GitHub Releases

## Requisiti

- Android 7.0+ (minSdk 24)
- Per l'installazione diretta: Minecraft → *Impostazioni → Archiviazione → Archiviazione esterna*,
  poi nell'app **⋮ → Cartella di Minecraft…** e seleziona `games/com.mojang`

## Build

```bash
gradle assembleDebug      # APK debug
gradle assembleRelease    # release con R8 (non firmata senza keystore)
gradle :app:lintDebug     # report lint (risorse inutilizzate)
sh scripts/find-unused.sh # elenco risorse/file orfani
```

JDK 17, Gradle 8.7, AGP 8.5.2.

## Firma e release

1. Genera il keystore (una volta, **backup offline obbligatorio**):
   ```bash
   keytool -genkeypair -v -keystore release.keystore -alias mcaddon \
     -keyalg RSA -keysize 2048 -validity 10000
   ```
2. In locale: copia `keystore.properties.example` → `keystore.properties` e compila i valori.
3. Su GitHub → *Settings → Secrets and variables → Actions*:

   | Secret | Valore |
   |---|---|
   | `SIGNING_KEYSTORE_BASE64` | il keystore in base64 (vedi sotto) |
   | `SIGNING_KEYSTORE_PASSWORD` | password del keystore |
   | `SIGNING_KEY_ALIAS` | alias della chiave (es. `mcaddon`) |
   | `SIGNING_KEY_PASSWORD` | password della chiave |

   Keystore in base64:
   - Linux: `base64 -w0 release.keystore > ks.b64`
   - macOS: `base64 -i release.keystore | tr -d '\n' > ks.b64`
   - Windows PowerShell: `[Convert]::ToBase64String([IO.File]::ReadAllBytes("release.keystore")) | Set-Content -NoNewline ks.b64`

4. Pubblica una versione:
   ```bash
   # aggiorna versionCode e versionName in app/build.gradle, poi
   git tag v1.3.0 && git push origin v1.3.0
   ```
   `release.yml` verifica che il tag corrisponda al `versionName`, builda l'APK firmato
   e crea la GitHub Release con l'asset `MCAddon-Importer-vX.Y.Z.apk`.

> Senza lo stesso keystore non puoi più aggiornare l'app già installata: conserva il backup.
> L'APK debug e l'APK release hanno firme diverse: disinstalla la debug prima di installare la release.

## Struttura

```
app/src/main/java/com/example/mcaddonimporter/
├── MainActivity.kt        # lista pack, filtri, import, dettagli
├── AddonAdapter.kt        # RecyclerView + DiffUtil (contiene la data class Addon)
├── PackInfoReader.kt      # lettura manifest/icone dallo ZIP
├── MinecraftImporter.kt   # intent verso Minecraft / Preview
├── DirectInstaller.kt     # estrazione diretta in com.mojang + pulizia file obsoleti
├── MojangWorlds.kt        # mondi e pack attivi (JSON)
├── WorldsActivity.kt      # gestione pack per mondo
├── WorldAdapter.kt
├── UpdateChecker.kt       # GitHub Releases API
└── UpdatePrompt.kt
```
