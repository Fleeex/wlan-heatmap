package app.wlanheatmap.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class UpdateInfo(val build: Int, val url: String, val sizeBytes: Long)

@Serializable
private data class GhAsset(
    val name: String,
    @SerialName("browser_download_url") val url: String,
    val size: Long = 0,
)

@Serializable
private data class GhRelease(val body: String? = null, val assets: List<GhAsset> = emptyList())

/**
 * Update über das GitHub-Release „latest“: Die CI schreibt `build=<Nummer>` in die Release-Notiz
 * und hängt die APK an. Die App vergleicht die Nummer mit ihrer eigenen versionCode.
 */
object Updater {
    private const val RELEASE_URL = "https://api.github.com/repos/Fleeex/wlan-heatmap/releases/tags/latest"
    private const val APK_MIME = "application/vnd.android.package-archive"
    private val json = Json { ignoreUnknownKeys = true }

    @Suppress("DEPRECATION")
    fun currentBuild(context: Context): Int =
        context.packageManager.getPackageInfo(context.packageName, 0).versionCode

    /** Liefert das neueste Release oder null, wenn keins gefunden wurde. */
    fun fetchLatest(): UpdateInfo? {
        val conn = URL(RELEASE_URL).openConnection() as HttpURLConnection
        conn.setRequestProperty("Accept", "application/vnd.github+json")
        conn.connectTimeout = 10_000
        conn.readTimeout = 15_000
        try {
            if (conn.responseCode != 200) error("GitHub antwortet mit HTTP ${conn.responseCode}")
            val release = json.decodeFromString<GhRelease>(conn.inputStream.bufferedReader().readText())
            val build = Regex("build=(\\d+)").find(release.body.orEmpty())?.groupValues?.get(1)?.toIntOrNull()
                ?: return null
            val apk = release.assets.firstOrNull { it.name.endsWith(".apk") } ?: return null
            return UpdateInfo(build, apk.url, apk.size)
        } finally {
            conn.disconnect()
        }
    }

    /** Lädt die APK in den Cache und prüft Paketname und Version, bevor installiert wird. */
    @Suppress("DEPRECATION")
    fun download(context: Context, info: UpdateInfo, onProgress: (Float) -> Unit): File {
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val file = File(dir, "update.apk")

        val conn = URL(info.url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        try {
            if (conn.responseCode != 200) error("Download fehlgeschlagen (HTTP ${conn.responseCode})")
            val total = if (info.sizeBytes > 0) info.sizeBytes else conn.contentLengthLong
            var done = 0L
            conn.inputStream.use { input ->
                file.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (total > 0) onProgress((done.toFloat() / total).coerceIn(0f, 1f))
                    }
                }
            }
        } finally {
            conn.disconnect()
        }

        val archive = context.packageManager.getPackageArchiveInfo(file.path, 0)
            ?: error("Heruntergeladene Datei ist keine gültige APK")
        check(archive.packageName == context.packageName) { "APK gehört zu einer anderen App" }
        check(archive.versionCode > currentBuild(context)) { "APK ist nicht neuer als die installierte Version" }
        return file
    }

    /** Startet die Installation. false = Berechtigung „Unbekannte Apps installieren“ fehlt noch. */
    fun install(context: Context, file: File): Boolean {
        if (!context.packageManager.canRequestPackageInstalls()) {
            context.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            return false
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        context.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, APK_MIME)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        return true
    }
}
