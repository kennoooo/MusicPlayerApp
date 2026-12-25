package com.example.musicplayer

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

typealias Screen = suspend MainActivity.(LinearLayout) -> Unit

class MainActivity : Activity() {
    companion object {
        val stack = mutableListOf<Screen>()
        var tab = 0
    }

    val scope = MainScope()
    var style = Style()
    var me = -1
    val dao by lazy { Db.dao(this) }

    private lateinit var scroll: ScrollView
    private lateinit var mini: LinearLayout
    private lateinit var tabs: LinearLayout
    private var renderId = 0
    private var shownTrack = 0
    private var shownPlaying = false
    var onTick: (() -> Unit)? = null

    private var pickResult: (suspend (Intent) -> Unit)? = null
    private var permissionResult: (() -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Player.init(this)
        runBlocking { loadStyle() }
        buildRoot()
        if (me < 0) showAuth() else if (stack.isEmpty()) openTab(0) else render()
    }

    private suspend fun loadStyle() {
        val prefs = prefs()
        me = prefs[Keys.user] ?: -1
        Player.userId = me
        val system = resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        val dark = when (prefs[Keys.theme]) {
            "Светлая" -> false
            "Тёмная" -> true
            else -> system
        }
        setTheme(if (dark) android.R.style.Theme_Material_NoActionBar else android.R.style.Theme_Material_Light_NoActionBar)
        style = Style(
            dark,
            android.graphics.Color.parseColor(accents[prefs[Keys.accent]] ?: "#1DB954"),
            when (prefs[Keys.textSize]) {
                "Мелкий" -> 0.85f
                "Крупный" -> 1.2f
                else -> 1f
            },
            prefs[Keys.compact] == "Да",
            prefs[Keys.covers] != "Нет"
        )
    }

    private fun buildRoot() {
        val root = column()
        root.setBackgroundColor(style.background)
        root.fitsSystemWindows = true
        scroll = ScrollView(this)
        mini = column()
        tabs = row()
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        root.add(mini)
        root.add(tabs)
        window.statusBarColor = style.background
        setContentView(root)
        if (Build.VERSION.SDK_INT >= 26) window.navigationBarColor = style.background
        if (!style.dark) {
            var flags = android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            if (Build.VERSION.SDK_INT >= 26) flags = flags or android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = flags
        }
    }

    override fun onStart() {
        super.onStart()
        Player.onChange = {
            val id = Player.current?.id ?: 0
            if (::scroll.isInitialized && me >= 0 && (id != shownTrack || Player.playing != shownPlaying)) render()
        }
        Player.onTick = { onTick?.invoke() }
        if (::scroll.isInitialized && me >= 0) render()
    }

    override fun onStop() {
        Player.onChange = null
        Player.onTick = null
        super.onStop()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    fun go(screen: Screen) {
        stack.add(screen)
        render(false)
    }

    fun openTab(number: Int) {
        tab = number
        stack.clear()
        val screens: List<Screen> = listOf({ homeScreen(it) }, { libraryScreen(it) }, { searchScreen(it) }, { statsScreen(it) }, { profileScreen(it) })
        go(screens[number])
    }

    fun back() {
        if (stack.size > 1) {
            stack.removeAt(stack.lastIndex)
            render(false)
        }
    }

    fun render(keepScroll: Boolean = true) {
        val screen = stack.lastOrNull() ?: return
        val number = ++renderId
        val y = if (keepScroll) scroll.scrollY else 0
        scope.launch {
            onTick = null
            shownTrack = Player.current?.id ?: 0
            shownPlaying = Player.playing
            val page = column()
            page.setPadding(dp(16), dp(12), dp(16), dp(12))
            if (stack.size > 1) page.addView(button("← Назад") { back() }, -2, -2)
            screen(this@MainActivity, page)
            if (number != renderId) return@launch
            scroll.removeAllViews()
            scroll.addView(page)
            scroll.post { scroll.scrollTo(0, y) }
            drawBars()
        }
    }

    private fun drawBars() {
        mini.removeAllViews()
        tabs.removeAllViews()
        val track = Player.current
        if (track != null) {
            val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
            bar.max = 1000
            bar.progressTintList = android.content.res.ColorStateList.valueOf(style.accent)
            mini.add(bar)
            val line = row()
            line.setBackgroundColor(style.surface)
            line.setPadding(dp(8), 0, dp(8), 0)
            val name = label("${track.info.title} · ${track.info.artist}", 14f)
            name.maxLines = 1
            name.setOnClickListener { go { playerScreen(it) } }
            line.add(name, 0, 1f)
            line.add(button(if (Player.playing) "❚❚" else "▶") { Player.toggle() }, dp(56))
            line.add(button("⏭") { Player.next() }, dp(56))
            mini.add(line)
            val previous = onTick
            val update = { bar.progress = (Player.position * 1000 / maxOf(1L, Player.duration)).toInt() }
            update()
            onTick = {
                previous?.invoke()
                update()
            }
        }
        listOf("Главная", "Медиатека", "Поиск", "Статы", "Профиль").forEachIndexed { i, name ->
            tabs.add(button(name, i == tab) { openTab(i) }.apply {
                textSize = 11f
                setPadding(0, 0, 0, 0)
                maxLines = 1
            }, 0, 1f)
        }
    }

    private fun showAuth() {
        val page = column()
        page.setPadding(dp(24), dp(48), dp(24), dp(24))
        authScreen(page)
        scroll.removeAllViews()
        scroll.addView(page)
        mini.removeAllViews()
        tabs.removeAllViews()
    }

    fun signIn(id: Int) {
        scope.launch {
            save(Keys.user, id)
            me = id
            Player.userId = id
            if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
            openTab(0)
        }
    }

    fun signOut() {
        Player.stop()
        scope.launch {
            save(Keys.user, -1)
            me = -1
            stack.clear()
            showAuth()
        }
    }

    fun pick(intent: Intent, result: suspend (Intent) -> Unit) {
        pickResult = result
        try {
            startActivityForResult(intent, 1)
        } catch (e: Exception) {
            toast("На устройстве нет подходящего приложения")
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val action = pickResult
        pickResult = null
        if (resultCode == RESULT_OK && data != null && action != null) scope.launch {
            action(data)
            render()
        }
    }

    fun withPermission(vararg names: String, action: () -> Unit) {
        if (names.any { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) {
            action()
        } else {
            permissionResult = action
            requestPermissions(arrayOf(*names), 1)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != 1) return
        if (grantResults.any { it == PackageManager.PERMISSION_GRANTED }) permissionResult?.invoke()
        else toast("Без разрешения функция не работает")
        permissionResult = null
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (stack.size > 1) back() else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }
}
