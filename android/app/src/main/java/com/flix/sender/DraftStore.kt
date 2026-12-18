package com.flix.sender

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/** Only app-private files and verified metadata survive process death. Never grants URI permissions. */
internal class DraftStore(private val directory: File) {
    private val manifest get() = File(directory, "pending.json")

    fun save(items: List<SharedItem>) {
        directory.mkdirs()
        val entries = JSONArray()
        for (item in items) {
            val preview = File(directory, "${item.id}.preview")
            if (!preview.exists()) preview.writeBytes(item.previewBytes)
            entries.put(JSONObject().put("id", item.id).put("name", item.name).put("bytes", item.bytes)
                .put("sha256", item.sha256).put("mime", item.mime).put("kind", item.kind.name)
                .put("link", item.link).put("openInSafari", item.openInSafari).put("created", item.file.lastModified()))
        }
        val temporary = File(directory, "pending.new")
        temporary.writeText(entries.toString())
        if (!temporary.renameTo(manifest)) throw IOException("Couldn't keep this transfer for retry.")
    }

    fun load(now: Long = System.currentTimeMillis()): List<SharedItem> {
        directory.mkdirs()
        val recovered = runCatching {
            if (!manifest.exists() || manifest.length() > 64 * 1024) return@runCatching emptyList()
            val entries = JSONArray(manifest.readText())
            require(entries.length() <= 16)
            (0 until entries.length()).mapNotNull { index ->
                runCatching {
                    val entry = entries.getJSONObject(index)
                    val id = UUID.fromString(entry.getString("id"))
                    val file = File(directory, id.toString())
                    val preview = File(directory, "$id.preview")
                    require(now - entry.getLong("created") in 0..86_400_000)
                    require(file.isFile && file.length() == entry.getLong("bytes") && file.length() in 1..SharedItem.MAX_BYTES)
                    require(preview.length() <= 512 * 1024)
                    val sha = file.inputStream().use { input ->
                        val digest = MessageDigest.getInstance("SHA-256")
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            digest.update(buffer, 0, count)
                        }
                        digest.digest().hex()
                    }
                    require(sha == entry.getString("sha256"))
                    val kind = ItemKind.valueOf(entry.getString("kind"))
                    val note = if (kind == ItemKind.Text) {
                        require(file.length() <= SharedItem.MAX_TEXT_BYTES)
                        file.readBytes().decodeToString(throwOnInvalidSequence = true)
                    } else null
                    SharedItem(id, file, entry.getString("name"), file.length(), sha, entry.getString("mime"),
                        if (preview.isFile) preview.readBytes() else byteArrayOf(), kind,
                        entry.optString("link").takeIf { it.isNotBlank() && it != "null" }, note,
                        openInSafari = kind == ItemKind.Link && entry.optBoolean("openInSafari"))
                }.getOrNull()
            }
        }.getOrElse { emptyList() }
        val kept = recovered.flatMap { listOf(it.id.toString(), "${it.id}.preview") }.toSet()
        directory.listFiles()?.filter { it.name !in kept && it.name !in setOf("pending.json", "pending.new") }
            ?.forEach { it.delete() }
        save(recovered)
        return recovered
    }

    fun clear() {
        directory.listFiles()?.forEach { it.delete() }
        save(emptyList())
    }

    fun discard(item: SharedItem) {
        item.file.delete()
        File(directory, "${item.id}.preview").delete()
    }
}
