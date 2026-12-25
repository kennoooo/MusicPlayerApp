package com.example.musicplayer

import android.Manifest
import android.content.Intent
import android.graphics.Bitmap
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.text.InputType
import android.widget.LinearLayout
import android.widget.SeekBar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

private var query = ""
private var filterGenre = "Все жанры"
private var filterYear = "Любой год"
private var filterRating = "Любой рейтинг"
private var librarySection = 0
private var statsPeriod = 0
private var statsGroup = 0
private var recorder: MediaRecorder? = null
private var recordFile: File? = null

private fun hash(password: String, salt: String) =
    MessageDigest.getInstance("SHA-256").digest((salt + password).toByteArray()).joinToString("") { "%02x".format(it) }

fun MainActivity.authScreen(page: LinearLayout) {
    page.title(this, "Мой плеер")
    val login = field("Логин")
    val password = field("Пароль (от 4 символов)", type = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
    page.add(login)
    page.add(password)
    page.button(this, "Войти", true) {
        scope.launch {
            val user = dao.findUser(login.text.toString().trim())
            if (user != null && user.passwordHash == hash(password.text.toString(), user.salt)) signIn(user.id)
            else toast("Неверный логин или пароль")
        }
    }
    page.button(this, "Зарегистрироваться") {
        val name = login.text.toString().trim()
        val pass = password.text.toString()
        scope.launch {
            when {
                name.isEmpty() || pass.length < 4 -> toast("Введите логин и пароль от 4 символов")
                dao.findUser(name) != null -> toast("Такой логин уже есть")
                else -> {
                    val salt = UUID.randomUUID().toString()
                    signIn(dao.addUser(User(login = name, passwordHash = hash(pass, salt), salt = salt)).toInt())
                }
            }
        }
    }
    page.button(this, "Продолжить как гость") { signIn(0) }
}

private fun MainActivity.addTracks() {
    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
        .addCategory(Intent.CATEGORY_OPENABLE)
        .setType("audio/*")
        .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
    pick(intent) { data ->
        val clip = data.clipData
        val uris = if (clip != null) (0 until clip.itemCount).map { clip.getItemAt(it).uri } else listOfNotNull(data.data)
        toast("Импорт: ${uris.size}…")
        val added = uris.mapNotNull { Library.import(this, it) }
        if (added.size < uris.size) toast("Не удалось добавить: ${uris.size - added.size}")
        if (added.isNotEmpty()) notifyNew(added)
    }
}

private suspend fun MainActivity.notifyNew(added: List<Content>) {
    val follows = follows()
    val followed = added.map { it.artist }.filter { it in follows }.distinct()
    val manager = getSystemService(android.app.NotificationManager::class.java)
    if (Build.VERSION.SDK_INT >= 26) {
        manager.createNotificationChannel(android.app.NotificationChannel("new", "Новинки", android.app.NotificationManager.IMPORTANCE_DEFAULT))
    }
    @Suppress("DEPRECATION")
    val builder = if (Build.VERSION.SDK_INT >= 26) android.app.Notification.Builder(this, "new") else android.app.Notification.Builder(this)
    val text = if (followed.isEmpty()) "Добавлено треков: ${added.size}" else "Новинки от: ${followed.joinToString()}"
    manager.notify(2, builder.setSmallIcon(android.R.drawable.ic_media_play).setContentTitle("Медиатека обновлена").setContentText(text).setAutoCancel(true).build())
    toast(text)
}

private suspend fun MainActivity.follows(): Set<String> =
    (prefs()[Keys.follows(me)] ?: "").split("\n").filter { it.isNotEmpty() }.toSet()

fun MainActivity.trackMenu(track: Track, extra: List<Pair<String, () -> Unit>> = emptyList()) {
    choose(track.info.title, listOf<Pair<String, () -> Unit>>(
        "Добавить в очередь" to {
            Player.addToQueue(track)
            toast("Добавлено в очередь")
        },
        "Играть следующим" to { Player.addToQueue(track, true) },
        "Добавить в плейлист" to { addToPlaylist(track) },
        "Нравится / убрать" to { toggleFavorite(track) },
        "О треке" to { go { trackScreen(it, track.id) } },
        "Удалить из приложения" to {
            confirm("Удалить «${track.info.title}» вместе с его статистикой?") {
                scope.launch {
                    Library.delete(this@trackMenu, track)
                    render()
                }
            }
        }
    ) + extra)
}

private fun MainActivity.toggleFavorite(track: Track) {
    scope.launch {
        val old = dao.userContentOne(me, track.id) ?: UserContent(me, track.id)
        dao.saveUserContent(old.copy(favorite = !old.favorite))
        toast(if (old.favorite) "Убрано из любимых" else "Добавлено в любимые")
        render()
    }
}

private fun MainActivity.addToPlaylist(track: Track) {
    scope.launch {
        val lists = dao.playlists(me)
        suspend fun put(id: Int) {
            val items = dao.items(id)
            if (items.any { it.contentId == track.id }) toast("Трек уже в плейлисте")
            else {
                dao.addItem(PlaylistItem(playlistId = id, contentId = track.id, position = (items.maxOfOrNull { it.position } ?: 0) + 1))
                toast("Добавлено")
            }
            render()
        }
        choose("Плейлист", listOf<Pair<String, () -> Unit>>("+ Новый плейлист" to {
            ask("Название плейлиста") { name ->
                scope.launch { put(dao.addPlaylist(Playlist(userId = me, name = name)).toInt()) }
            }
        }) + lists.map { list -> list.name to { scope.launch { put(list.id) }; Unit } })
    }
}

private fun LinearLayout.tracks(activity: MainActivity, list: List<Track>, name: String, extra: (Int) -> List<Pair<String, () -> Unit>> = { emptyList() }) {
    list.forEachIndexed { i, track ->
        val mark = if (Player.current?.id == track.id) "♪ " else ""
        item(activity, mark + track.info.title, "${track.info.artist} · ${time(track.info.duration)}", track.info.cover,
            menu = { activity.trackMenu(track, extra(i)) }) { Player.play(list, i, name) }
    }
}

private fun LinearLayout.playButtons(activity: MainActivity, list: List<Track>, name: String) {
    if (list.isEmpty()) return
    buttons(activity, "▶ Слушать" to { Player.play(list, 0, name) }, "🔀 Вперемешку" to {
        if (!Player.shuffle) Player.toggleShuffle()
        Player.play(list, list.indices.random(), name)
    })
}

suspend fun MainActivity.homeScreen(page: LinearLayout) {
    val all = dao.tracks()
    val events = dao.events(me, 0)
    val counts = events.groupingBy { it.contentId }.eachCount()
    val sections = prefs()[Keys.sections] ?: "111"
    page.title(this, "Главная")
    page.button(this, "+ Добавить треки", true) { addTracks() }
    if (all.isEmpty()) {
        page.text(this, "Пока пусто. Добавьте музыку из памяти телефона.", style.hint)
        return
    }
    if (sections[0] == '1') {
        page.title(this, "Недавно добавленные")
        page.carousel(this, all.sortedByDescending { it.info.addedAt }.take(10), "Недавно добавленные")
    }
    val popular = all.filter { (counts[it.id] ?: 0) > 0 }.sortedByDescending { counts[it.id] }.take(10)
    if (sections[1] == '1' && popular.isNotEmpty()) {
        page.title(this, "Часто слушаете")
        page.carousel(this, popular, "Часто слушаете")
    }
    if (sections[2] == '1') {
        val byId = all.associateBy { it.id }
        val liked = events.mapNotNull { byId[it.contentId]?.info }
        val genres = liked.map { it.genre }.filter { it != "Без жанра" }.toSet()
        val artists = liked.map { it.artist }.toSet()
        val advice = all.sortedWith(compareByDescending<Track> {
            (if (it.info.artist in artists) 2 else 0) + (if (it.info.genre in genres) 1 else 0)
        }.thenBy { counts[it.id] ?: 0 }).take(10)
        page.title(this, "Вам может понравиться")
        page.carousel(this, advice, "Рекомендации")
    }
    page.title(this, "Жанры")
    all.groupBy { it.info.genre }.toSortedMap().forEach { (genre, list) ->
        page.item(this, genre, "Треков: ${list.size}", showCover = false) { go { groupScreen(it, genre) { t -> t.info.genre == genre } } }
    }
}

suspend fun MainActivity.groupScreen(page: LinearLayout, name: String, match: (Track) -> Boolean) {
    val list = dao.tracks().filter(match)
    page.title(this, name)
    page.playButtons(this, list, name)
    page.tracks(this, list, name)
}

private suspend fun MainActivity.artistScreen(page: LinearLayout, artist: String) {
    val follows = follows()
    val list = dao.tracks().filter { it.info.artist == artist }
    val ids = list.map { it.id }.toSet()
    page.title(this, artist)
    page.text(this, "Прослушиваний: ${dao.events(me, 0).count { it.contentId in ids }}", style.hint)
    page.button(this, if (artist in follows) "✓ Вы подписаны" else "Подписаться", artist in follows) {
        scope.launch {
            val next = if (artist in follows) follows - artist else follows + artist
            save(Keys.follows(me), next.joinToString("\n"))
            render()
        }
    }
    page.playButtons(this, list, artist)
    page.tracks(this, list, artist)
}

suspend fun MainActivity.libraryScreen(page: LinearLayout) {
    val all = dao.tracks()
    val byId = all.associateBy { it.id }
    page.title(this, "Медиатека")
    val names = listOf("Треки", "Любимые", "Плейлисты", "Альбомы", "Артисты", "История")
    names.chunked(3).forEachIndexed { row, group ->
        val items = group.mapIndexed { i, name -> name to { librarySection = row * 3 + i; render() } }
        page.buttons(this, *items.toTypedArray(), active = librarySection - row * 3)
    }
    when (librarySection) {
        0 -> {
            page.buttons(this, "+ Файлы" to { addTracks() }, (if (recorder == null) "🎤 Записать" else "■ Стоп запись") to { record() })
            page.playButtons(this, all, "Все треки")
            page.tracks(this, all, "Все треки")
        }
        1 -> {
            val liked = dao.userContent(me).filter { it.favorite }.mapNotNull { byId[it.contentId] }
            page.playButtons(this, liked, "Любимые")
            page.tracks(this, liked, "Любимые")
        }
        2 -> {
            page.button(this, "+ Новый плейлист", true) {
                ask("Название плейлиста") { name ->
                    scope.launch {
                        dao.addPlaylist(Playlist(userId = me, name = name))
                        render()
                    }
                }
            }
            dao.playlists(me).forEach { list ->
                page.item(this, list.name, "Треков: ${dao.items(list.id).size}", showCover = false) { go { playlistScreen(it, list.id) } }
            }
        }
        3 -> all.groupBy { it.info.album to it.info.artist }.forEach { (key, list) ->
            page.item(this, key.first, "${key.second} · треков: ${list.size}", list.first().info.cover) {
                go { groupScreen(it, key.first) { t -> t.info.album == key.first && t.info.artist == key.second } }
            }
        }
        4 -> all.groupBy { it.info.artist }.toSortedMap().forEach { (artist, list) ->
            page.item(this, artist, "Треков: ${list.size}", list.first().info.cover) { go { artistScreen(it, artist) } }
        }
        else -> {
            val format = SimpleDateFormat("dd.MM HH:mm", Locale.getDefault())
            dao.events(me, 0).take(100).forEach { event ->
                val track = byId[event.contentId] ?: return@forEach
                page.item(this, track.info.title, "${format.format(Date(event.time))} · ${track.info.artist}", track.info.cover,
                    menu = { trackMenu(track) }) { Player.play(listOf(track), 0, "История") }
            }
        }
    }
}

private fun MainActivity.record() {
    val active = recorder
    if (active == null) {
        withPermission(Manifest.permission.RECORD_AUDIO) {
            val file = File(filesDir, UUID.randomUUID().toString() + ".m4a")
            @Suppress("DEPRECATION")
            val next = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else MediaRecorder()
            try {
                Player.pause()
                next.setAudioSource(MediaRecorder.AudioSource.MIC)
                next.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                next.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                next.setAudioSamplingRate(44100)
                next.setAudioEncodingBitRate(128000)
                next.setOutputFile(file.absolutePath)
                next.prepare()
                next.start()
                recorder = next
                recordFile = file
                toast("Идёт запись")
            } catch (e: Exception) {
                next.release()
                toast("Микрофон недоступен")
            }
            render()
        }
    } else {
        val file = recordFile ?: return
        recorder = null
        try {
            active.stop()
            ask("Название записи", "Моя запись") { name ->
                scope.launch {
                    val content = Library.register(this@record, file, name, "microphone")
                    dao.updateContent(content.copy(title = name))
                    render()
                }
            }
        } catch (e: Exception) {
            file.delete()
            toast("Запись слишком короткая")
        }
        active.release()
        render()
    }
}

private suspend fun MainActivity.playlistScreen(page: LinearLayout, id: Int) {
    val playlist = dao.playlists(me).find { it.id == id } ?: return
    val byId = dao.tracks().associateBy { it.id }
    val items = dao.items(id).filter { it.contentId in byId }
    val list = items.map { byId.getValue(it.contentId) }
    page.title(this, playlist.name)
    page.text(this, "Треков: ${list.size} · ${time(list.sumOf { it.info.duration })}", style.hint)
    page.buttons(this, "Переименовать" to {
        ask("Новое название", playlist.name) { name ->
            scope.launch {
                dao.updatePlaylist(playlist.copy(name = name))
                render()
            }
        }
    }, "Удалить" to {
        confirm("Удалить плейлист?") {
            scope.launch {
                dao.clearPlaylist(id)
                dao.deletePlaylist(id)
                back()
            }
        }
    })
    page.button(this, "+ Добавить треки", true) {
        val free = byId.values.filter { track -> items.none { it.contentId == track.id } }.sortedBy { it.info.title }
        val checked = BooleanArray(free.size)
        android.app.AlertDialog.Builder(this)
            .setTitle("Выберите треки")
            .setMultiChoiceItems(free.map { "${it.info.title} — ${it.info.artist}" }.toTypedArray(), checked) { _, i, value -> checked[i] = value }
            .setPositiveButton("Добавить") { _, _ ->
                scope.launch {
                    var position = items.maxOfOrNull { it.position } ?: 0
                    free.filterIndexed { i, _ -> checked[i] }.forEach {
                        dao.addItem(PlaylistItem(playlistId = id, contentId = it.id, position = ++position))
                    }
                    render()
                }
            }
            .show()
    }
    page.playButtons(this, list, playlist.name)
    fun swap(a: Int, b: Int) {
        if (b !in items.indices) return
        scope.launch {
            dao.updateItem(items[a].copy(position = items[b].position))
            dao.updateItem(items[b].copy(position = items[a].position))
            render()
        }
    }
    page.tracks(this, list, playlist.name) { i ->
        listOf<Pair<String, () -> Unit>>(
            "Выше" to { swap(i, i - 1) },
            "Ниже" to { swap(i, i + 1) },
            "Убрать из плейлиста" to {
                scope.launch {
                    dao.deleteItem(items[i].id)
                    render()
                }
                Unit
            }
        )
    }
}

suspend fun MainActivity.searchScreen(page: LinearLayout) {
    val all = dao.tracks()
    page.title(this, "Поиск")
    val input = field("Название, исполнитель, альбом", query)
    page.add(input)
    val genres = listOf("Все жанры") + all.map { it.info.genre }.distinct().sorted()
    val years = listOf("Любой год") + all.map { it.info.year }.filter { it > 0 }.distinct().sortedDescending().map { it.toString() }
    val ratings = listOf("Любой рейтинг", "1+", "2+", "3+", "4+", "5+")
    val results = column()
    fun show() {
        query = input.text.toString()
        val found = all.filter {
            val info = it.info
            "${info.title} ${info.artist} ${info.album}".contains(query.trim(), true) &&
                (filterGenre == genres[0] || info.genre == filterGenre) &&
                (filterYear == years[0] || info.year.toString() == filterYear) &&
                (filterRating == ratings[0] || info.rating >= filterRating.take(1).toInt())
        }
        results.removeAllViews()
        results.text(this, "Найдено: ${found.size}", style.hint)
        results.tracks(this, found, "Поиск")
    }
    page.add(spinner(genres, filterGenre) { filterGenre = it; render() })
    page.add(spinner(years, filterYear) { filterYear = it; render() })
    page.add(spinner(ratings, filterRating) { filterRating = it; render() })
    input.addTextChangedListener(object : android.text.TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = show()
        override fun afterTextChanged(s: android.text.Editable?) {}
    })
    show()
    page.add(results)
}

private suspend fun MainActivity.trackScreen(page: LinearLayout, id: Int) {
    val track = dao.tracks().find { it.id == id }
    if (track == null) {
        page.text(this, "Трек удалён")
        return
    }
    val info = track.info
    val mine = dao.userContentOne(me, id) ?: UserContent(me, id)
    val plays = dao.events(me, 0).count { it.contentId == id }
    fun update(content: Content) {
        scope.launch {
            dao.updateContent(content)
            Player.update(track.copy(info = content))
            render()
        }
    }
    page.addView(picture(info.cover, 200))
    page.title(this, info.title)
    page.text(this, "${info.artist}\nАльбом: ${info.album}\nЖанр: ${info.genre}\nГод: ${if (info.year > 0) info.year else "—"}\nДлительность: ${time(info.duration)}\nПрослушиваний: $plays")
    if (info.description.isNotEmpty()) page.text(this, info.description, style.hint)
    val stars = row()
    for (i in 1..5) stars.add(button(if (i <= info.rating) "★" else "☆") { update(info.copy(rating = i)) }, 0, 1f)
    page.add(stars)
    page.buttons(this, "▶ Играть" to { Player.play(listOf(track), 0, info.title) }, "Фрагмент 30 с" to {
        val start = info.duration / 3
        Player.play(listOf(track), 0, "Фрагмент", start, start + 30000)
    })
    if (mine.progress > 0) page.button(this, "Продолжить с ${time(mine.progress)}") { Player.play(listOf(track), 0, info.title, mine.progress) }
    if (mine.bookmark > 0) page.button(this, "С закладки ${time(mine.bookmark)}") { Player.play(listOf(track), 0, info.title, mine.bookmark) }
    page.button(this, if (mine.favorite) "♥ В любимых" else "♡ В любимые", mine.favorite) { toggleFavorite(track) }
    page.button(this, "В очередь") {
        Player.addToQueue(track)
        toast("Добавлено в очередь")
    }
    page.button(this, "В плейлист") { addToPlaylist(track) }
    page.button(this, "Изменить информацию") {
        choose("Что изменить", listOf<Pair<String, () -> Unit>>(
            "Название" to { ask("Название", info.title) { update(info.copy(title = it)) } },
            "Исполнитель" to { ask("Исполнитель", info.artist) { update(info.copy(artist = it)) } },
            "Альбом" to { ask("Альбом", info.album) { update(info.copy(album = it)) } },
            "Жанр" to { ask("Жанр", info.genre) { update(info.copy(genre = it)) } },
            "Год" to { ask("Год") { update(info.copy(year = it.toIntOrNull() ?: 0)) } },
            "Описание" to { ask("Описание", info.description) { update(info.copy(description = it)) } },
            "Обложка из галереи" to {
                pick(Intent(Intent.ACTION_GET_CONTENT).setType("image/*")) { data ->
                    val bitmap = data.data?.let { uri -> contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it) } }
                    if (bitmap != null) {
                        val changed = info.copy(cover = Library.saveImage(this, bitmap))
                        dao.updateContent(changed)
                        Player.update(track.copy(info = changed))
                    }
                }
            }
        ))
    }
    page.button(this, if (info.lyrics == null) "Прикрепить текст (.lrc / .txt)" else "Заменить текст песни") {
        pick(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")) { data ->
            val text = data.data?.let { uri ->
                withContext(Dispatchers.IO) { contentResolver.openInputStream(uri)?.use { it.readBytes() } }
            }
            if (text != null && text.size < 100000) {
                val changed = info.copy(lyrics = String(text))
                dao.updateContent(changed)
                Player.update(track.copy(info = changed))
            } else toast("Нужен небольшой текстовый файл")
        }
    }
    page.button(this, "Исполнитель: ${info.artist}") { go { artistScreen(it, info.artist) } }
}

suspend fun MainActivity.playerScreen(page: LinearLayout) {
    val track = Player.current
    if (track == null) {
        page.text(this, "Ничего не играет")
        return
    }
    val info = track.info
    val favorite = dao.userContentOne(me, track.id)?.favorite == true
    page.text(this, "Играет из: ${Player.sourceName}", style.hint)
    page.addView(picture(info.cover, 260))
    page.title(this, info.title)
    page.text(this, "${info.artist} · ${info.album}", style.hint)
    val bar = SeekBar(this)
    bar.max = info.duration.toInt()
    bar.progressTintList = android.content.res.ColorStateList.valueOf(style.accent)
    bar.thumbTintList = android.content.res.ColorStateList.valueOf(style.accent)
    val clock = label("", 13f, style.hint)
    val lyric = label("", 18f, style.accent, true)
    val lines = info.lyrics?.let { Library.lyricLines(it) } ?: emptyList()
    var dragging = false
    bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
            if (fromUser) clock.text = "${time(progress.toLong())} / ${time(info.duration)}"
        }

        override fun onStartTrackingTouch(seekBar: SeekBar) {
            dragging = true
        }

        override fun onStopTrackingTouch(seekBar: SeekBar) {
            dragging = false
            Player.seek(seekBar.progress.toLong())
        }
    })
    val update = {
        if (!dragging) {
            bar.progress = Player.position.toInt()
            clock.text = "${time(Player.position)} / ${time(info.duration)}"
            lyric.text = lines.lastOrNull { it.first <= Player.position }?.second ?: ""
        }
    }
    update()
    onTick = update
    page.add(bar)
    page.add(clock)
    page.buttons(this, "⏮" to { Player.previous() }, (if (Player.playing) "❚❚" else "▶") to { Player.toggle() }, "⏭" to { Player.next() })
    val repeats = listOf("Повтор: нет", "Повтор: всё", "Повтор: один")
    page.buttons(this, (if (Player.shuffle) "🔀 вкл" else "🔀 выкл") to { Player.toggleShuffle(); render() },
        repeats[Player.repeat] to { Player.repeat = (Player.repeat + 1) % 3; render() })
    page.buttons(this, (if (favorite) "♥" else "♡") to { toggleFavorite(track) }, "Очередь" to { go { queueScreen(it) } },
        "Закладка" to {
            val position = Player.position
            scope.launch {
                val old = dao.userContentOne(me, track.id) ?: UserContent(me, track.id)
                dao.saveUserContent(old.copy(bookmark = position))
                toast("Закладка: ${time(position)}")
            }
            Unit
        }, "О треке" to { go { trackScreen(it, track.id) } })
    if (lines.isNotEmpty()) page.add(lyric) else info.lyrics?.let { page.text(this, it) }
}

private fun MainActivity.queueScreen(page: LinearLayout) {
    page.title(this, "Очередь")
    Player.current?.let {
        page.text(this, "Сейчас играет", style.hint)
        page.item(this, it.info.title, it.info.artist, it.info.cover) {}
    }
    if (Player.queue.isNotEmpty()) {
        page.title(this, "Далее в очереди")
        page.button(this, "Очистить очередь") {
            Player.queue.clear()
            render()
        }
        Player.queue.forEachIndexed { i, track ->
            page.item(this, track.info.title, track.info.artist, track.info.cover, menu = {
                choose(track.info.title, listOf<Pair<String, () -> Unit>>(
                    "Выше" to {
                        if (i > 0) Player.queue.add(i - 1, Player.queue.removeAt(i))
                        render()
                    },
                    "Ниже" to {
                        if (i < Player.queue.lastIndex) Player.queue.add(i + 1, Player.queue.removeAt(i))
                        render()
                    },
                    "Убрать" to {
                        Player.queue.removeAt(i)
                        render()
                    }
                ))
            }) {}
        }
    }
    if (Player.upcoming.isNotEmpty()) {
        page.title(this, "Затем из: ${Player.sourceName}")
        Player.upcoming.take(50).forEachIndexed { i, track ->
            page.item(this, track.info.title, track.info.artist, track.info.cover) { Player.skipTo(i) }
        }
    }
}

suspend fun MainActivity.statsScreen(page: LinearLayout) {
    val periods = listOf("Всё время" to 0L, "30 дней" to 30L, "7 дней" to 7L)
    val days = periods[statsPeriod].second
    val events = dao.events(me, if (days == 0L) 0 else System.currentTimeMillis() - days * 86400000)
    val byId = dao.tracks().associateBy { it.id }
    page.title(this, "Статистика")
    page.buttons(this, *periods.mapIndexed { i, p -> p.first to { statsPeriod = i; render() } }.toTypedArray(), active = statsPeriod)
    page.add(label("${events.size}", 48f, style.accent, true))
    page.text(this, if (days == 0L) "всего прослушиваний" else "прослушиваний за $days дней")
    val minutes = events.sumOf { it.listened } / 60000
    page.text(this, "Время: ${minutes / 60} ч ${minutes % 60} мин", style.hint)
    val groups = listOf("Треки", "Альбомы", "Артисты")
    page.buttons(this, *groups.mapIndexed { i, g -> g to { statsGroup = i; render() } }.toTypedArray(), active = statsGroup)
    events.mapNotNull { byId[it.contentId] }
        .groupBy {
            when (statsGroup) {
                0 -> it.id.toString()
                1 -> it.info.album + "\n" + it.info.artist
                else -> it.info.artist
            }
        }
        .values.sortedByDescending { it.size }
        .forEachIndexed { i, list ->
            val info = list.first().info
            val name = listOf(info.title, info.album, info.artist)[statsGroup]
            val detail = if (statsGroup == 2) "" else "${info.artist} · "
            page.item(this, "${i + 1}. $name", "${detail}прослушиваний: ${list.size}", info.cover) {
                when (statsGroup) {
                    0 -> go { trackScreen(it, info.id) }
                    1 -> go { groupScreen(it, info.album) { t -> t.info.album == info.album && t.info.artist == info.artist } }
                    else -> go { artistScreen(it, info.artist) }
                }
            }
        }
}

suspend fun MainActivity.profileScreen(page: LinearLayout) {
    val prefs = prefs()
    val name = dao.user(me)?.login ?: "Гость"
    page.title(this, "Профиль")
    page.addView(picture(prefs[Keys.avatar(me)], 120))
    page.title(this, name)
    page.button(this, "Сделать фото профиля") {
        withPermission(Manifest.permission.CAMERA) {
            pick(Intent(MediaStore.ACTION_IMAGE_CAPTURE)) { data ->
                @Suppress("DEPRECATION")
                val photo = data.extras?.get("data") as? Bitmap
                if (photo != null) save(Keys.avatar(me), Library.saveImage(this, photo))
            }
        }
    }
    page.text(this, "Город: ${prefs[Keys.city(me)] ?: "не определён"}")
    page.button(this, "Определить местоположение") {
        withPermission(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION) { locate() }
    }
    page.title(this, "Подписки")
    val follows = follows()
    if (follows.isEmpty()) page.text(this, "Подписаться можно на странице исполнителя.", style.hint)
    follows.sorted().forEach { artist ->
        page.item(this, artist, "Исполнитель", showCover = false) { go { artistScreen(it, artist) } }
    }
    page.title(this, "Настройки")
    page.button(this, "Внешний вид") { go { appearanceScreen(it) } }
    page.button(this, "Выйти из аккаунта") { signOut() }
}

@Suppress("DEPRECATION", "MissingPermission")
private fun MainActivity.locate() {
    val manager = getSystemService(android.content.Context.LOCATION_SERVICE) as LocationManager
    fun show(location: Location) {
        scope.launch {
            val city = withContext(Dispatchers.IO) {
                try {
                    Geocoder(this@locate).getFromLocation(location.latitude, location.longitude, 1)?.firstOrNull()?.locality
                } catch (e: Exception) {
                    null
                }
            } ?: "%.3f, %.3f".format(location.latitude, location.longitude)
            save(Keys.city(me), city)
            render()
        }
    }
    try {
        val providers = manager.getProviders(true).filter { it != LocationManager.PASSIVE_PROVIDER }
        val last = providers.mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }.maxByOrNull { it.time }
        if (last != null) {
            show(last)
            return
        }
        val provider = providers.find { it == LocationManager.NETWORK_PROVIDER } ?: providers.firstOrNull()
        if (provider == null) {
            toast("Включите геолокацию")
            return
        }
        toast("Определяю…")
        manager.requestSingleUpdate(provider, object : LocationListener {
            override fun onLocationChanged(location: Location) = show(location)
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
        }, android.os.Looper.getMainLooper())
    } catch (e: Exception) {
        toast("Нет доступа к местоположению")
    }
}

private suspend fun MainActivity.appearanceScreen(page: LinearLayout) {
    val prefs = prefs()
    page.title(this, "Внешний вид")
    fun option(title: String, key: androidx.datastore.preferences.core.Preferences.Key<String>, values: List<String>, initial: String) {
        page.text(this, title)
        page.add(spinner(values, prefs[key] ?: initial) {
            scope.launch {
                save(key, it)
                recreate()
            }
        })
    }
    option("Тема", Keys.theme, listOf("Как в системе", "Светлая", "Тёмная"), "Как в системе")
    option("Акцентный цвет", Keys.accent, accents.keys.toList(), "Зелёный")
    option("Размер текста", Keys.textSize, listOf("Мелкий", "Обычный", "Крупный"), "Обычный")
    option("Компактные списки", Keys.compact, listOf("Нет", "Да"), "Нет")
    option("Показывать обложки", Keys.covers, listOf("Да", "Нет"), "Да")
    val sections = prefs[Keys.sections] ?: "111"
    page.title(this, "Блоки на главной")
    listOf("Недавно добавленные", "Часто слушаете", "Вам может понравиться").forEachIndexed { i, title ->
        val on = sections[i] == '1'
        page.button(this, (if (on) "✓ " else "✗ ") + title, on) {
            scope.launch {
                save(Keys.sections, sections.substring(0, i) + (if (on) "0" else "1") + sections.substring(i + 1))
                render()
            }
        }
    }
}
