package com.evey.m88s

import android.content.ContentValues
import android.content.Context
import android.os.Handler
import android.provider.MediaStore
import org.json.JSONObject
import java.io.InputStream

/**
 * 안경에 저장된 사진·영상·녹음을 폰의 갤러리(M88S 폴더)로 가져온다.
 * 안경의 파일은 지우지 않고, 가져온 것은 기억해 다시 받지 않는다. 모든 함수는 메인 스레드에서 부른다.
 */
class MediaImport(
    private val context: Context,
    private val main: Handler,
    private val wifi: GlassesWifi,
    private val finished: () -> Unit,
) {
    data class Entry(val name: String, val size: Long, val created: Long)

    private val prefs = context.getSharedPreferences("imported", Context.MODE_PRIVATE)
    private var saved = 0

    @Volatile
    private var cancelled = false

    private var job: GlassesWifi.Job? = null

    fun start() {
        job = wifi.run(::copy) { failure ->
            val strings = Lang.wrap(context)
            if (failure != null) Glasses.add(strings.getString(R.string.import_failed, saved, failure.message.orEmpty()))
            else Glasses.add(strings.getString(R.string.import_done, saved))
            finished()
        }
    }

    fun cancel() {
        cancelled = true
        job?.let(wifi::cancel)
        finished()
    }

    private fun copy(http: GlassesHttp) {
        val new = entries(http.files()).filter { collection(it.name) != null && !prefs.contains(key(it)) }
        new.forEachIndexed { index, entry ->
            if (cancelled) return
            main.post { if (!cancelled) Glasses.importProgress = "${index + 1}/${new.size}" }
            http.open(entry.name.removePrefix("/")).use { save(entry.name, it.body!!.byteStream()) }
            prefs.edit().putBoolean(key(entry), true).apply()
            saved++
        }
    }

    private fun key(entry: Entry) = "${entry.name}:${entry.size}"

    private fun save(path: String, input: InputStream) {
        val target = collection(path)!!
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, path.substringAfterLast('/'))
            put(MediaStore.MediaColumns.MIME_TYPE, target.mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${target.folder}/M88S")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(target.uri, values) ?: error("cannot create $path")
        runCatching {
            resolver.openOutputStream(uri)!!.use { input.copyTo(it) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        }.onFailure {
            resolver.delete(uri, null, null) // 받다 만 파일은 남기지 않는다.
            throw it
        }
    }

    private class Target(val uri: android.net.Uri, val folder: String, val mime: String)

    private fun collection(name: String) = when (name.substringAfterLast('.').lowercase()) {
        "jpg" -> Target(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "Pictures", "image/jpeg")
        "mp4" -> Target(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "Movies", "video/mp4")
        "aac" -> Target(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, "Music", "audio/aac")
        else -> null
    }

    companion object {
        /** 파일 목록의 모든 항목. */
        fun entries(list: JSONObject): List<Entry> {
            val folders = list.optJSONArray("info") ?: return emptyList()
            return (0 until folders.length()).flatMap { i ->
                val files = folders.getJSONObject(i).optJSONArray("files")
                (0 until (files?.length() ?: 0)).map {
                    val file = files!!.getJSONObject(it)
                    Entry(file.optString("name"), file.optLong("size"),
                        file.optString("createtimestr").toLongOrNull() ?: 0L)
                }
            }
        }
    }
}
