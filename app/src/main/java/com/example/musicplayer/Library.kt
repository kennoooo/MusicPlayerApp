package com.example.musicplayer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

object Library {
    fun fileName(context: Context, uri: Uri): String {
        context.contentResolver.query(uri, null, null, null, null)?.use {
            val column = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (it.moveToFirst() && column >= 0) return it.getString(column)
        }
        return uri.lastPathSegment ?: "track"
    }

    suspend fun import(context: Context, uri: Uri): Content? = withContext(Dispatchers.IO) {
        val name = fileName(context, uri)
        val file = File(context.filesDir, UUID.randomUUID().toString() + "." + name.substringAfterLast('.', "mp3"))
        try {
            context.contentResolver.openInputStream(uri)!!.use { input ->
                file.outputStream().use { input.copyTo(it) }
            }
            register(context, file, name.substringBeforeLast('.'), uri.toString())
        } catch (e: Exception) {
            file.delete()
            null
        }
    }

    suspend fun register(context: Context, file: File, fallback: String, url: String): Content = withContext(Dispatchers.IO) {
        val reader = MediaMetadataRetriever()
        try {
            reader.setDataSource(file.absolutePath)
            fun read(key: Int, other: String) = reader.extractMetadata(key)?.trim()?.ifEmpty { null } ?: other
            val content = Content(
                title = read(MediaMetadataRetriever.METADATA_KEY_TITLE, fallback),
                artist = read(MediaMetadataRetriever.METADATA_KEY_ARTIST, "Неизвестный исполнитель"),
                album = read(MediaMetadataRetriever.METADATA_KEY_ALBUM, "Без альбома"),
                genre = read(MediaMetadataRetriever.METADATA_KEY_GENRE, "Без жанра"),
                year = read(MediaMetadataRetriever.METADATA_KEY_YEAR, "0").take(4).toIntOrNull() ?: 0,
                description = "",
                rating = 0,
                url = url,
                duration = read(MediaMetadataRetriever.METADATA_KEY_DURATION, "0").toLong(),
                addedAt = System.currentTimeMillis(),
                cover = reader.embeddedPicture?.let { saveCover(context, it) },
                lyrics = null
            )
            val dao = Db.dao(context)
            val id = dao.addContent(content).toInt()
            dao.addDownload(Downloads(id, file.absolutePath, "готово"))
            content.copy(id = id)
        } finally {
            reader.release()
        }
    }

    private fun saveCover(context: Context, bytes: ByteArray): String? {
        val source = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        return saveImage(context, source)
    }

    fun saveImage(context: Context, source: Bitmap): String {
        val file = File(context.filesDir, UUID.randomUUID().toString() + ".jpg")
        file.outputStream().use { Bitmap.createScaledBitmap(source, 400, 400, true).compress(Bitmap.CompressFormat.JPEG, 85, it) }
        return file.absolutePath
    }

    suspend fun delete(context: Context, track: Track) {
        Player.remove(track.id)
        val dao = Db.dao(context)
        dao.deleteContent(track.id)
        dao.deleteDownload(track.id)
        dao.deleteUserContent(track.id)
        dao.deleteFromPlaylists(track.id)
        dao.deleteEvents(track.id)
        File(track.path).delete()
        track.info.cover?.let { File(it).delete() }
    }

    fun lyricLines(text: String): List<Pair<Long, String>> {
        val pattern = Regex("\\[(\\d+):(\\d+)(?:[.:](\\d+))?\\]")
        return text.lines().flatMap { line ->
            val words = line.replace(pattern, "").trim()
            pattern.findAll(line).map {
                val minutes = it.groupValues[1].toLong()
                val seconds = it.groupValues[2].toLong()
                val part = it.groupValues[3].padEnd(3, '0').take(3).toLong()
                (minutes * 60 + seconds) * 1000 + part to words
            }.toList()
        }.sortedBy { it.first }
    }
}
