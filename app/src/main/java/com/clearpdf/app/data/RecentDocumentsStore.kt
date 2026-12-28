package com.clearpdf.app.data

import android.content.Context
import com.clearpdf.app.domain.DocumentType
import com.clearpdf.app.domain.RecentDocument
import org.json.JSONArray
import org.json.JSONObject

object RecentDocumentsCodec {
    const val MAX_RECENTS = 30
    const val MAX_PROGRESS_ENTRIES = 100

    fun encodeRecents(items: List<RecentDocument>): String {
        val array = JSONArray()
        for (doc in items.take(MAX_RECENTS)) {
            val obj = JSONObject()
                .put("uri", doc.uriString)
                .put("name", doc.displayName)
                .put("size", doc.fileSizeBytes)
                .put("lastPage", doc.lastPage)
                .put("pageCount", doc.pageCount)
                .put("openedAt", doc.lastOpenedAt)
                .put("persistable", doc.hasPersistablePermission)
                .put("docType", doc.docType.name)
            array.put(obj)
        }
        return array.toString()
    }

    fun decodeRecents(json: String?): List<RecentDocument> {
        if (json.isNullOrBlank()) return emptyList()
        return try {
            val array = JSONArray(json)
            val list = ArrayList<RecentDocument>(array.length())
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val uri = obj.optString("uri")
                if (uri.isBlank()) continue
                val name = obj.optString("name", "Document.pdf")
                list.add(
                    RecentDocument(
                        uriString = uri,
                        displayName = name,
                        fileSizeBytes = obj.optLong("size", 0L),
                        lastPage = obj.optInt("lastPage", 0).coerceAtLeast(0),
                        pageCount = obj.optInt("pageCount", 0).coerceAtLeast(0),
                        lastOpenedAt = obj.optLong("openedAt", 0L),
                        hasPersistablePermission = obj.optBoolean("persistable", false),
                        docType = DocumentType.fromStoredName(
                            obj.optString("docType", ""),
                            fallbackFileName = name
                        )
                    )
                )
            }
            list.sortedByDescending { it.lastOpenedAt }.take(MAX_RECENTS)
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun upsertRecent(
        existing: List<RecentDocument>,
        incoming: RecentDocument,
        maxCount: Int = MAX_RECENTS
    ): List<RecentDocument> {
        val filtered = existing.filterNot { it.uriString == incoming.uriString }
        return (listOf(incoming) + filtered)
            .sortedByDescending { it.lastOpenedAt }
            .take(maxCount)
    }

    fun encodeProgress(progress: Map<String, Int>): String {
        val obj = JSONObject()
        val entries = progress.entries.toList().takeLast(MAX_PROGRESS_ENTRIES)
        for ((key, value) in entries) {
            obj.put(key, value.coerceAtLeast(0))
        }
        return obj.toString()
    }

    fun decodeProgress(json: String?): Map<String, Int> {
        if (json.isNullOrBlank()) return emptyMap()
        return try {
            val obj = JSONObject(json)
            val map = LinkedHashMap<String, Int>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                map[key] = obj.optInt(key, 0).coerceAtLeast(0)
            }
            map
        } catch (_: Exception) {
            emptyMap()
        }
    }

    fun resolveSavedPage(
        uriString: String,
        fingerprintKey: String,
        progress: Map<String, Int>
    ): Int {
        return progress[uriString] ?: progress[fingerprintKey] ?: 0
    }
}

class RecentDocumentsStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getRecents(persistableOnly: Boolean = true): List<RecentDocument> {
        val all = RecentDocumentsCodec.decodeRecents(prefs.getString(KEY_RECENTS, null))
        return if (persistableOnly) all.filter { it.hasPersistablePermission } else all
    }

    fun recordDocument(doc: RecentDocument) {
        val existing = RecentDocumentsCodec.decodeRecents(prefs.getString(KEY_RECENTS, null))
        val updated = RecentDocumentsCodec.upsertRecent(existing, doc)

        val progress = RecentDocumentsCodec.decodeProgress(prefs.getString(KEY_PROGRESS, null)).toMutableMap()
        progress[doc.uriString] = doc.lastPage.coerceAtLeast(0)
        if (doc.displayName.isNotBlank() && doc.fileSizeBytes > 0L) {
            progress[doc.fingerprintKey()] = doc.lastPage.coerceAtLeast(0)
        }

        prefs.edit()
            .putString(KEY_RECENTS, RecentDocumentsCodec.encodeRecents(updated))
            .putString(KEY_PROGRESS, RecentDocumentsCodec.encodeProgress(progress))
            .apply()
    }

    fun getSavedPage(uriString: String, displayName: String, fileSizeBytes: Long): Int {
        val progress = RecentDocumentsCodec.decodeProgress(prefs.getString(KEY_PROGRESS, null))
        val fingerprint = RecentDocument.fingerprint(displayName, fileSizeBytes)
        return RecentDocumentsCodec.resolveSavedPage(uriString, fingerprint, progress)
    }

    fun removeRecent(uriString: String) {
        val existing = RecentDocumentsCodec.decodeRecents(prefs.getString(KEY_RECENTS, null))
        val updated = existing.filterNot { it.uriString == uriString }
        prefs.edit()
            .putString(KEY_RECENTS, RecentDocumentsCodec.encodeRecents(updated))
            .apply()
    }

    fun clearRecents() {
        prefs.edit()
            .remove(KEY_RECENTS)
            .apply()
    }

    fun isNightReadingMode(): Boolean {
        return prefs.getBoolean(KEY_NIGHT_READING_MODE, false)
    }

    fun setNightReadingMode(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_NIGHT_READING_MODE, enabled).apply()
    }

    fun getSkippedUpdateTag(): String? {
        return prefs.getString(KEY_SKIPPED_UPDATE_TAG, null)
    }

    fun setSkippedUpdateTag(tag: String) {
        prefs.edit().putString(KEY_SKIPPED_UPDATE_TAG, tag).apply()
    }

    companion object {
        private const val PREFS_NAME = "clear_pdf_prefs"
        private const val KEY_RECENTS = "recent_documents"
        private const val KEY_PROGRESS = "page_progress"
        private const val KEY_NIGHT_READING_MODE = "night_reading_mode"
        private const val KEY_SKIPPED_UPDATE_TAG = "skipped_update_tag"
    }
}
