package com.example.musicplayer

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

object Player {
    private lateinit var app: Context
    private var media: MediaPlayer? = null
    private var prepared = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val handler = Handler(Looper.getMainLooper())

    var userId = 0
    var current: Track? = null
        private set
    var playing = false
        private set
    var shuffle = false
        private set
    var repeat = 0

    val queue = mutableListOf<Track>()
    private var original = listOf<Track>()
    private var source = mutableListOf<Track>()
    private var index = 0
    private val history = mutableListOf<Track>()
    var sourceName = ""
        private set

    var onChange: (() -> Unit)? = null
    var onTick: (() -> Unit)? = null

    private var listened = 0L
    private var eventId = 0L
    private var counted = false
    private var stopAt = 0L
    private var startAt = 0L

    private val focus = AudioManager.OnAudioFocusChangeListener { change ->
        if (change < 0) pause()
    }

    private val ticker = object : Runnable {
        override fun run() {
            val track = current
            if (playing && prepared && track != null) {
                listened += 500
                val need = minOf(30000L, maxOf(1000L, track.info.duration / 2))
                if (!counted && listened >= need) countPlay(track)
                if (stopAt > 0 && position >= stopAt) {
                    stopAt = 0
                    pause()
                }
                onTick?.invoke()
            }
            handler.postDelayed(this, 500)
        }
    }

    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        handler.post(ticker)
    }

    val position: Long get() = if (prepared) media?.currentPosition?.toLong() ?: 0 else 0
    val duration: Long get() = current?.info?.duration ?: 0

    val upcoming: List<Track> get() = source.drop(index + 1)

    fun play(list: List<Track>, start: Int, name: String, from: Long = 0, limit: Long = 0) {
        if (list.isEmpty()) return
        current?.let { history.add(it) }
        original = list.toList()
        sourceName = name
        val first = list[start]
        if (shuffle) {
            source = (listOf(first) + list.filterIndexed { i, _ -> i != start }.shuffled()).toMutableList()
            index = 0
        } else {
            source = list.toMutableList()
            index = start
        }
        open(first, from, limit)
    }

    private fun open(track: Track, from: Long = 0, limit: Long = 0) {
        flush()
        media?.release()
        prepared = false
        current = track
        startAt = from
        stopAt = limit
        listened = 0
        eventId = 0
        counted = false
        playing = true
        val player = MediaPlayer()
        media = player
        try {
            player.setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
            )
            player.setWakeMode(app, PowerManager.PARTIAL_WAKE_LOCK)
            player.setDataSource(track.path)
            player.setOnPreparedListener {
                prepared = true
                if (startAt > 0) it.seekTo(startAt.toInt())
                if (playing) start()
                changed()
            }
            player.setOnCompletionListener { next(true) }
            player.setOnErrorListener { _, _, _ ->
                prepared = false
                playing = false
                Toast.makeText(app, "Не удалось воспроизвести файл", Toast.LENGTH_SHORT).show()
                changed()
                true
            }
            player.prepareAsync()
        } catch (e: Exception) {
            playing = false
            Toast.makeText(app, "Не удалось открыть файл", Toast.LENGTH_SHORT).show()
        }
        changed()
        startService()
    }

    @Suppress("DEPRECATION")
    private fun start() {
        val audio = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audio.requestAudioFocus(focus, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
        media?.start()
        playing = true
    }

    fun toggle() {
        if (playing) pause() else resume()
    }

    fun resume() {
        val track = current ?: return
        if (!prepared) {
            open(track)
            return
        }
        start()
        changed()
    }

    fun pause() {
        if (current == null) return
        if (prepared && media?.isPlaying == true) media?.pause()
        playing = false
        flush()
        changed()
    }

    fun seek(ms: Long) {
        if (!prepared) return
        stopAt = 0
        media?.seekTo(ms.toInt())
        changed()
    }

    fun next(auto: Boolean = false) {
        val track = current ?: return
        if (auto && repeat == 2) {
            open(track)
            return
        }
        history.add(track)
        when {
            queue.isNotEmpty() -> open(queue.removeAt(0))
            index + 1 < source.size -> open(source[++index])
            repeat == 1 && source.isNotEmpty() -> {
                index = 0
                open(source[0])
            }
            else -> {
                history.removeAt(history.lastIndex)
                seek(0)
                pause()
                listened = 0
                eventId = 0
                counted = false
            }
        }
    }

    fun previous() {
        if (position > 3000 || history.isEmpty()) {
            seek(0)
            return
        }
        val track = history.removeAt(history.lastIndex)
        val found = source.indexOfFirst { it.id == track.id }
        if (found >= 0) index = found
        open(track)
    }

    fun addToQueue(track: Track, first: Boolean = false) {
        if (current == null) {
            play(listOf(track), 0, "Очередь")
            return
        }
        if (first) queue.add(0, track) else queue.add(track)
        changed()
    }

    fun skipTo(position: Int) {
        current?.let { history.add(it) }
        index += position + 1
        open(source[index])
    }

    fun toggleShuffle() {
        shuffle = !shuffle
        val track = source.getOrNull(index) ?: return
        if (shuffle) {
            source = (listOf(track) + original.filter { it.id != track.id }.shuffled()).toMutableList()
            index = 0
        } else {
            source = original.toMutableList()
            index = source.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
        }
        changed()
    }

    fun update(track: Track) {
        if (current?.id == track.id) current = track
        queue.replaceAll { if (it.id == track.id) track else it }
        source.replaceAll { if (it.id == track.id) track else it }
        original = original.map { if (it.id == track.id) track else it }
        changed()
    }

    fun remove(id: Int) {
        queue.removeAll { it.id == id }
        history.removeAll { it.id == id }
        original = original.filter { it.id != id }
        val before = source.take(index + 1).count { it.id == id }
        source.removeAll { it.id == id }
        index -= before
        if (current?.id == id) stop() else changed()
    }

    fun stop() {
        flush()
        media?.release()
        media = null
        prepared = false
        playing = false
        current = null
        eventId = 0
        counted = false
        queue.clear()
        history.clear()
        source.clear()
        original = emptyList()
        index = 0
        changed()
        app.stopService(Intent(app, PlaybackService::class.java))
    }

    private fun countPlay(track: Track) {
        counted = true
        val time = listened
        val user = userId
        scope.launch {
            val id = Db.dao(app).addEvent(PlayEvent(userId = user, contentId = track.id, time = System.currentTimeMillis(), listened = time))
            if (current?.id == track.id) eventId = id
        }
    }

    private fun flush() {
        val track = current ?: return
        val id = eventId
        val time = listened
        val pos = position
        val user = userId
        scope.launch {
            val dao = Db.dao(app)
            if (id > 0) dao.setListened(id, time)
            val old = dao.userContentOne(user, track.id) ?: UserContent(user, track.id)
            if (pos > 0) dao.saveUserContent(old.copy(progress = if (pos >= track.info.duration - 2000) 0 else pos))
        }
    }

    private fun changed() {
        PlaybackService.instance?.refresh()
        onChange?.invoke()
    }

    private fun startService() {
        if (PlaybackService.instance != null) return
        val intent = Intent(app, PlaybackService::class.java)
        try {
            if (Build.VERSION.SDK_INT >= 26) app.startForegroundService(intent) else app.startService(intent)
        } catch (e: Exception) {
            Toast.makeText(app, "Фоновое воспроизведение недоступно", Toast.LENGTH_SHORT).show()
        }
    }
}
