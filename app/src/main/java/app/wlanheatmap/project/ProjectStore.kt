package app.wlanheatmap.project

import android.content.Context
import app.wlanheatmap.model.Floor
import app.wlanheatmap.model.Project
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/** Projekte als JSON-Dateien im App-Speicher (filesDir/projects/<id>.json). */
class ProjectStore(context: Context) {
    private val dir = File(context.applicationContext.filesDir, "projects").apply { mkdirs() }
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    data class Summary(val id: String, val name: String, val updatedAtMs: Long, val floors: Int)

    @Synchronized
    fun list(): List<Summary> = dir.listFiles { f -> f.extension == "json" }.orEmpty().mapNotNull { f ->
        runCatching { load(f.nameWithoutExtension) }.getOrNull()?.let { Summary(it.id, it.name, it.updatedAtMs, it.floors.size) }
    }.sortedByDescending { it.updatedAtMs }

    @Synchronized
    fun load(id: String): Project? {
        val f = File(dir, "$id.json")
        if (!f.exists()) return null
        return json.decodeFromString<Project>(f.readText())
    }

    /** Schreibt atomar (erst temporäre Datei, dann umbenennen), damit ein Absturz nichts zerstört. */
    @Synchronized
    fun save(p: Project) {
        val tmp = File(dir, "${p.id}.json.tmp")
        tmp.writeText(json.encodeToString(Project.serializer(), p))
        val target = File(dir, "${p.id}.json")
        if (!tmp.renameTo(target)) {
            target.delete()
            tmp.renameTo(target)
        }
    }

    @Synchronized
    fun delete(id: String) {
        File(dir, "$id.json").delete()
    }

    fun lastOpenedId(): String? = prefs().getString(KEY_LAST, null)

    fun setLastOpened(id: String) {
        prefs().edit().putString(KEY_LAST, id).apply()
    }

    private val ctx = context.applicationContext
    private fun prefs() = ctx.getSharedPreferences("projects", Context.MODE_PRIVATE)

    companion object {
        private const val KEY_LAST = "last_project"

        fun newId(): String = UUID.randomUUID().toString().take(8)

        fun newProject(name: String): Project {
            val now = System.currentTimeMillis()
            return Project(newId(), name, now, now, listOf(Floor(newId(), "Erdgeschoss")))
        }
    }
}
