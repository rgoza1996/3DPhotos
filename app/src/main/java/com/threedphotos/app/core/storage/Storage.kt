package com.threedphotos.app.core.storage
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.threedphotos.app.core.model.*
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.serializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.nio.file.*
import java.util.UUID

class MediaFileStore(private val filesDir: File) {
    companion object {
        private val ID_REGEX = Regex("""^[a-zA-Z0-9_-]+$""")
        private val FILE_REGEX = Regex("""^[a-zA-Z0-9_-]+(\.[a-zA-Z0-9]{1,10})?$""")
    }
    fun validateId(id: String, field: String) {
        require(id.length in 1..128 && ID_REGEX.matches(id)) { "invalid " + field }
    }
    fun validateFilename(name: String) {
        require(name.length in 1..160 && FILE_REGEX.matches(name) && !name.contains("..")) { "invalid filename" }
    }
    fun projectDir(projectId: String): File {
        validateId(projectId, "projectId")
        return resolveUnder(File(filesDir, "projects"), projectId)
    }
    fun mediaDir(projectId: String): File {
        val d = File(projectDir(projectId), "media")
        d.mkdirs()
        return d
    }
    fun outputDir(projectId: String, outputId: String): File {
        validateId(outputId, "outputId")
        val d = File(projectDir(projectId), "outputs/" + outputId)
        d.mkdirs()
        return d
    }
    private fun resolveUnder(root: File, child: String): File {
        val c = File(root, child)
        val rootCanon = root.canonicalFile.toPath()
        val childCanon = c.canonicalFile.toPath()
        require(childCanon.startsWith(rootCanon)) { "traversal" }
        return c
    }
    fun atomicWrite(target: File, bytes: ByteArray) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, target.name + ".tmp")
        try {
            FileOutputStream(tmp).use { it.write(bytes); it.flush(); it.fd.sync() }
            try {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (e: AtomicMoveNotSupportedException) {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            try { tmp.delete() } catch (_: Exception) {}
        }
    }
}

@kotlinx.serialization.Serializable
data class PersistedPresetStore(val schemaVersion: Int = 1, val activePresetId: String = "builtin_low_poly", val userPresets: List<StylePreset> = emptyList())

class PresetRepository(private val filesDir: File) {
    private var store = PersistedPresetStore()
    private val file get() = File(filesDir, "presets/user_presets.json")
    private val jsonCfg = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }
    init { load() }
    fun load() {
        try {
            if (file.exists()) {
                val txt = file.readText()
                if (txt.isNotBlank()) store = jsonCfg.decodeFromString<PersistedPresetStore>(txt) else store = defaultStore()
            } else store = defaultStore()
        } catch (e: Exception) { recoverCorrupt() }
    }
    private fun defaultStore(): PersistedPresetStore = PersistedPresetStore(1,"builtin_low_poly", emptyList())
    private fun recoverCorrupt() {
        val dir = file.parentFile
        dir?.mkdirs()
        val corrupt = File(dir, "user_presets.json.corrupt")
        var target = corrupt
        try { file.copyTo(target, true) } catch (_: Exception) {}
        store = defaultStore()
        persist()
    }
    fun persist() {
        val dir = file.parentFile
        dir?.mkdirs()
        val bytes = jsonCfg.encodeToString(PersistedPresetStore.serializer(), store).toByteArray()
        val tmp = File(dir, "user_presets.json.tmp")
        FileOutputStream(tmp).use { it.write(bytes); it.flush(); it.fd.sync() }
        try { Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING) }
        catch (e: AtomicMoveNotSupportedException) { Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING) }
        try { tmp.delete() } catch (_: Exception) {}
    }
    fun builtIns(): List<StylePreset> {
        return com.threedphotos.app.core.prompts.BuiltInArtStyles.ALL.map { (id,name,settings) -> StylePreset("builtin_" + id.name.lowercase(), name, id, settings, true) }
    }
    fun all(): List<StylePreset> = builtIns() + store.userPresets
    fun active(): StylePreset = all().firstOrNull { it.id == store.activePresetId } ?: builtIns().first()
    fun save(p: StylePreset): StylePreset {
        val existing = all().firstOrNull { it.id == p.id }
        if (existing != null && existing.isBuiltIn) {
            val clone = p.copy(id = "user_" + UUID.randomUUID().toString().replace("-","").substring(0,8), name = if (p.name == existing.name) existing.name + " (Custom)" else p.name, isBuiltIn = false, updatedAtEpochMs = System.currentTimeMillis())
            store = store.copy(userPresets = store.userPresets + clone, activePresetId = clone.id)
            persist()
            return clone
        }
        val updated = p.copy(isBuiltIn = false, updatedAtEpochMs = System.currentTimeMillis())
        val list = store.userPresets.filter { it.id != updated.id } + updated
        store = store.copy(userPresets = list, activePresetId = updated.id)
        persist()
        return updated
    }
    fun delete(id: String) {
        if (id.startsWith("builtin_")) throw IllegalArgumentException("builtin immutable")
        val remaining = store.userPresets.filter { it.id != id }
        val newActive = if (store.activePresetId == id) "builtin_low_poly" else store.activePresetId
        store = store.copy(userPresets = remaining, activePresetId = newActive)
        persist()
    }
    fun setActive(id: String) { store = store.copy(activePresetId = id); persist() }
}

class ProjectDatabaseHelper(context: Context) : SQLiteOpenHelper(context, "threedphotos.db", null, 1) {
    override fun onConfigure(db: SQLiteDatabase) { super.onConfigure(db); db.setForeignKeyConstraintsEnabled(true) }
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE projects (projectId TEXT PRIMARY KEY NOT NULL, captureMode TEXT NOT NULL, createdAtEpochMs INTEGER NOT NULL, updatedAtEpochMs INTEGER NOT NULL, objectLabel TEXT, analysisSummary TEXT, projectJsonPath TEXT NOT NULL)")
        db.execSQL("CREATE TABLE assets (assetId TEXT PRIMARY KEY NOT NULL, projectId TEXT NOT NULL, title TEXT NOT NULL, summary TEXT NOT NULL, styleId TEXT NOT NULL, captureMode TEXT NOT NULL, settingsJson TEXT NOT NULL, approximationsJson TEXT NOT NULL, providerId TEXT NOT NULL, modelId TEXT NOT NULL, generatedAtEpochMs INTEGER NOT NULL, mediaDispatchNote TEXT, promptTokens INTEGER, completionTokens INTEGER, totalTokens INTEGER, meshCount INTEGER NOT NULL DEFAULT 0, triangleCount INTEGER NOT NULL DEFAULT 0, boundingSize REAL, previewImagePath TEXT, glbPath TEXT, assetCodePath TEXT NOT NULL, createdAtEpochMs INTEGER NOT NULL, updatedAtEpochMs INTEGER NOT NULL, FOREIGN KEY(projectId) REFERENCES projects(projectId) ON DELETE CASCADE)")
        db.execSQL("CREATE INDEX idx_assets_project_id ON assets(projectId)")
    }
    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {}
    override fun onOpen(db: SQLiteDatabase) { super.onOpen(db); db.execSQL("PRAGMA foreign_keys = ON;") }
}

private val jsonCfg = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }

interface ProjectIndex {
    fun upsertProject(p: CaptureProject)
    fun insertAsset(r: SavedAssetRecord)
    fun updateAsset(r: SavedAssetRecord)
    fun listAssets(): List<SavedAssetRecord>
    fun deleteAsset(assetId: String)
    fun getAsset(assetId: String): SavedAssetRecord?
    fun renameAsset(assetId: String, newTitle: String)
}

class SqliteProjectIndex(private val helper: ProjectDatabaseHelper) : ProjectIndex {
    override fun upsertProject(p: CaptureProject) {
        helper.writableDatabase.use { db ->
            db.beginTransaction()
            try {
                val cv = ContentValues().apply {
                    put("captureMode", p.captureMode.name)
                    put("createdAtEpochMs", p.createdAtEpochMs)
                    put("updatedAtEpochMs", p.updatedAtEpochMs)
                    put("objectLabel", p.objectLabel)
                    put("analysisSummary", p.analysisSummary)
                    put("projectJsonPath", p.projectJsonPath)
                }
                val updated = db.update("projects", cv, "projectId=?", arrayOf(p.projectId))
                if (updated == 0) {
                    val cv2 = ContentValues().apply {
                        put("projectId", p.projectId)
                        put("captureMode", p.captureMode.name)
                        put("createdAtEpochMs", p.createdAtEpochMs)
                        put("updatedAtEpochMs", p.updatedAtEpochMs)
                        put("objectLabel", p.objectLabel)
                        put("analysisSummary", p.analysisSummary)
                        put("projectJsonPath", p.projectJsonPath)
                    }
                    db.insertOrThrow("projects", null, cv2)
                }
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        }
    }
    override fun insertAsset(r: SavedAssetRecord) {
        helper.writableDatabase.use { db ->
            val cv = ContentValues().apply {
                put("assetId", r.assetId)
                put("projectId", r.projectId)
                put("title", r.title)
                put("summary", r.summary)
                put("styleId", r.styleId.name)
                put("captureMode", r.captureMode.name)
                put("settingsJson", jsonCfg.encodeToString(GenerationSettings.serializer(), r.settings))
                put("approximationsJson", jsonCfg.encodeToString(ListSerializer(String.serializer()), r.approximations))
                put("providerId", r.providerId)
                put("modelId", r.modelId)
                put("generatedAtEpochMs", r.generatedAtEpochMs)
                put("mediaDispatchNote", r.mediaDispatchNote)
                if (r.promptTokens != null) put("promptTokens", r.promptTokens)
                if (r.completionTokens != null) put("completionTokens", r.completionTokens)
                if (r.totalTokens != null) put("totalTokens", r.totalTokens)
                put("meshCount", r.meshCount)
                put("triangleCount", r.triangleCount)
                if (r.boundingSize != null) put("boundingSize", r.boundingSize.joinToString(",") { it.toString() })
                put("previewImagePath", r.previewImagePath)
                put("glbPath", r.glbPath)
                put("assetCodePath", r.assetCodePath)
                put("createdAtEpochMs", r.createdAtEpochMs)
                put("updatedAtEpochMs", r.updatedAtEpochMs)
            }
            db.insertOrThrow("assets", null, cv)
        }
    }
    override fun updateAsset(r: SavedAssetRecord) {
        helper.writableDatabase.use { db ->
            val cv = ContentValues().apply {
                put("title", r.title)
                put("summary", r.summary)
                put("styleId", r.styleId.name)
                put("captureMode", r.captureMode.name)
                put("settingsJson", jsonCfg.encodeToString(GenerationSettings.serializer(), r.settings))
                put("approximationsJson", jsonCfg.encodeToString(ListSerializer(String.serializer()), r.approximations))
                put("providerId", r.providerId)
                put("modelId", r.modelId)
                put("generatedAtEpochMs", r.generatedAtEpochMs)
                put("mediaDispatchNote", r.mediaDispatchNote)
                if (r.promptTokens != null) put("promptTokens", r.promptTokens)
                if (r.completionTokens != null) put("completionTokens", r.completionTokens)
                if (r.totalTokens != null) put("totalTokens", r.totalTokens)
                put("meshCount", r.meshCount)
                put("triangleCount", r.triangleCount)
                if (r.boundingSize != null) put("boundingSize", r.boundingSize.joinToString(",") { it.toString() })
                put("previewImagePath", r.previewImagePath)
                put("glbPath", r.glbPath)
                put("assetCodePath", r.assetCodePath)
                put("updatedAtEpochMs", System.currentTimeMillis())
            }
            db.update("assets", cv, "assetId=?", arrayOf(r.assetId))
        }
    }
    override fun listAssets(): List<SavedAssetRecord> {
        val out = mutableListOf<SavedAssetRecord>()
        helper.readableDatabase.use { db ->
            val c = db.rawQuery("SELECT * FROM assets ORDER BY createdAtEpochMs DESC, updatedAtEpochMs DESC", null)
            while (c.moveToNext()) out.add(rowToRecord(c))
            c.close()
        }
        return out
    }
    override fun deleteAsset(assetId: String) { helper.writableDatabase.use { it.delete("assets","assetId=?", arrayOf(assetId)) } }
    override fun renameAsset(assetId: String, newTitle: String) { helper.writableDatabase.use { db -> val cv = ContentValues().apply { put("title", newTitle) }; db.update("assets", cv, "assetId=?", arrayOf(assetId)) } }
    override fun getAsset(assetId: String): SavedAssetRecord? = helper.readableDatabase.use { db ->
        val c = db.rawQuery("SELECT * FROM assets WHERE assetId=?", arrayOf(assetId))
        if (c.moveToFirst()) { val r = rowToRecord(c); c.close(); r } else { c.close(); null }
    }
    private fun rowToRecord(c: Cursor): SavedAssetRecord {
        fun idx(n: String) = c.getColumnIndex(n)
        val bs: List<Float>? = if (c.isNull(idx("boundingSize"))) null else c.getString(idx("boundingSize")).split(",").mapNotNull { it.toFloatOrNull() }
        return SavedAssetRecord(c.getString(idx("assetId")), c.getString(idx("projectId")), c.getString(idx("title")), c.getString(idx("summary")), ArtStyleId.valueOf(c.getString(idx("styleId"))), CaptureMode.valueOf(c.getString(idx("captureMode"))), jsonCfg.decodeFromString(GenerationSettings.serializer(), c.getString(idx("settingsJson"))), jsonCfg.decodeFromString(ListSerializer(String.serializer()), c.getString(idx("approximationsJson"))), c.getString(idx("providerId")), c.getString(idx("modelId")), c.getLong(idx("generatedAtEpochMs")), c.getString(idx("mediaDispatchNote")), if (c.isNull(idx("promptTokens"))) null else c.getInt(idx("promptTokens")), if (c.isNull(idx("completionTokens"))) null else c.getInt(idx("completionTokens")), if (c.isNull(idx("totalTokens"))) null else c.getInt(idx("totalTokens")), c.getInt(idx("meshCount")), c.getInt(idx("triangleCount")), bs, c.getString(idx("previewImagePath")), c.getString(idx("glbPath")), c.getString(idx("assetCodePath")), c.getLong(idx("createdAtEpochMs")), c.getLong(idx("updatedAtEpochMs")))
    }
}

class FileBackedProjectIndex(private val filesDir: File) : ProjectIndex {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }
    override fun upsertProject(p: CaptureProject) {}
    override fun insertAsset(r: SavedAssetRecord) {
        val dir = File(filesDir, "projects/" + r.projectId + "/outputs/" + r.assetId)
        dir.mkdirs()
        File(dir, "asset_meta.json").writeText(json.encodeToString(SavedAssetRecord.serializer(), r))
    }
    override fun updateAsset(r: SavedAssetRecord) {
        val dir = File(filesDir, "projects/" + r.projectId + "/outputs/" + r.assetId)
        dir.mkdirs()
        File(dir, "asset_meta.json").writeText(json.encodeToString(SavedAssetRecord.serializer(), r))
    }
    override fun listAssets(): List<SavedAssetRecord> {
        val root = File(filesDir, "projects")
        if (!root.exists()) return emptyList()
        val list = mutableListOf<SavedAssetRecord>()
        root.walkTopDown().filter { it.name == "asset_meta.json" }.forEach { try { list.add(json.decodeFromString<SavedAssetRecord>(it.readText())) } catch (_: Exception) {} }
        return list.sortedByDescending { it.createdAtEpochMs }
    }
    override fun deleteAsset(assetId: String) {
        listAssets().firstOrNull { it.assetId == assetId }?.let { val dir = File(filesDir, "projects/" + it.projectId + "/outputs/" + it.assetId); dir.deleteRecursively() }
    }
    override fun renameAsset(assetId: String, newTitle: String) {
        val rec = listAssets().firstOrNull { it.assetId == assetId } ?: return
        val updated = rec.copy(title = newTitle, updatedAtEpochMs = System.currentTimeMillis())
        val dir = File(filesDir, "projects/" + rec.projectId + "/outputs/" + rec.assetId)
        File(dir, "asset_meta.json").writeText(json.encodeToString(SavedAssetRecord.serializer(), updated))
    }
    override fun getAsset(assetId: String): SavedAssetRecord? = listAssets().firstOrNull { it.assetId == assetId }
}

class ProjectRepository(private val index: ProjectIndex, private val mediaStore: MediaFileStore) {
    fun upsertProject(project: CaptureProject) { index.upsertProject(project) }
    fun insertAsset(record: SavedAssetRecord) { index.insertAsset(record) }
    fun updateAsset(record: SavedAssetRecord) { index.updateAsset(record) }
    fun getAsset(assetId: String): SavedAssetRecord? = index.getAsset(assetId)
    fun verifyMediaExists(projectId: String): Boolean {
        val dir = mediaStore.projectDir(projectId)
        val projJson = File(dir, "project.json")
        if (!projJson.exists() || projJson.length() == 0L) return false
        return true
    }
    fun list(): List<SavedAssetRecord> = index.listAssets()
    fun deleteAsset(assetId: String) { index.deleteAsset(assetId) }
    fun renameAsset(assetId: String, newTitle: String) { index.renameAsset(assetId, newTitle.trim().takeIf{it.isNotBlank()} ?: return) }
}
