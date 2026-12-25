package com.example.musicplayer

import android.app.AlertDialog
import android.content.res.ColorStateList
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast

val accents = linkedMapOf(
    "Зелёный" to "#1DB954",
    "Синий" to "#2979FF",
    "Фиолетовый" to "#8E5CF7",
    "Оранжевый" to "#F57C00",
    "Розовый" to "#E91E63"
)

class Style(
    val dark: Boolean = true,
    val accent: Int = Color.parseColor("#1DB954"),
    val scale: Float = 1f,
    val compact: Boolean = false,
    val covers: Boolean = true
) {
    val background = Color.parseColor(if (dark) "#121212" else "#FAFAFA")
    val surface = Color.parseColor(if (dark) "#242424" else "#ECECEC")
    val text = Color.parseColor(if (dark) "#FFFFFF" else "#141414")
    val hint = Color.parseColor(if (dark) "#A0A0A0" else "#666666")
}

fun MainActivity.dp(value: Int) = (value * resources.displayMetrics.density).toInt()

fun MainActivity.toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

fun time(ms: Long): String {
    val seconds = ms / 1000
    return "%d:%02d".format(seconds / 60, seconds % 60)
}

fun MainActivity.label(value: String, size: Float = 16f, color: Int = style.text, bold: Boolean = false) = TextView(this).apply {
    text = value
    textSize = size * style.scale
    setTextColor(color)
    if (bold) typeface = Typeface.DEFAULT_BOLD
    setPadding(0, dp(4), 0, dp(4))
}

fun LinearLayout.add(view: View, width: Int = ViewGroup.LayoutParams.MATCH_PARENT, weight: Float = 0f) {
    addView(view, LinearLayout.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT, weight))
}

fun MainActivity.row() = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
}

fun MainActivity.column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

fun LinearLayout.title(activity: MainActivity, value: String) {
    add(activity.label(value, 22f, bold = true))
}

fun LinearLayout.text(activity: MainActivity, value: String, color: Int = activity.style.text) {
    add(activity.label(value, color = color))
}

fun MainActivity.button(value: String, active: Boolean = false, action: () -> Unit) = Button(this).apply {
    text = value
    isAllCaps = false
    textSize = 14f * style.scale
    minWidth = 0
    minimumWidth = 0
    setPadding(dp(4), 0, dp(4), 0)
    backgroundTintList = ColorStateList.valueOf(if (active) style.accent else style.surface)
    setTextColor(if (active) Color.WHITE else style.text)
    setOnClickListener { action() }
}

fun LinearLayout.button(activity: MainActivity, value: String, active: Boolean = false, action: () -> Unit) {
    add(activity.button(value, active, action))
}

fun LinearLayout.buttons(activity: MainActivity, vararg items: Pair<String, () -> Unit>, active: Int = -1) {
    val line = activity.row()
    items.forEachIndexed { i, item -> line.add(activity.button(item.first, i == active, item.second), 0, 1f) }
    add(line)
}

fun MainActivity.picture(path: String?, size: Int) = ImageView(this).apply {
    val bitmap = path?.let { BitmapFactory.decodeFile(it, BitmapFactory.Options().apply { inSampleSize = if (size < 100) 4 else 1 }) }
    if (bitmap != null) setImageBitmap(bitmap) else {
        setImageResource(android.R.drawable.ic_media_play)
        setBackgroundColor(style.surface)
        setColorFilter(style.accent)
    }
    scaleType = ImageView.ScaleType.CENTER_CROP
    layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
}

fun LinearLayout.item(
    activity: MainActivity,
    title: String,
    subtitle: String,
    cover: String? = null,
    showCover: Boolean = true,
    menu: (() -> Unit)? = null,
    click: () -> Unit
) {
    val line = activity.row()
    val gap = activity.dp(if (activity.style.compact) 2 else 8)
    line.setPadding(0, gap, 0, gap)
    if (showCover && activity.style.covers) line.addView(activity.picture(cover, if (activity.style.compact) 36 else 52))
    val texts = activity.column()
    texts.setPadding(activity.dp(10), 0, 0, 0)
    texts.add(activity.label(title).apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    })
    texts.add(activity.label(subtitle, 13f, activity.style.hint).apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    })
    line.add(texts, 0, 1f)
    if (menu != null) line.add(activity.button("⋮") { menu() }, activity.dp(48))
    line.setOnClickListener { click() }
    add(line)
}

fun LinearLayout.carousel(activity: MainActivity, tracks: List<Track>, name: String) {
    val line = activity.row()
    line.gravity = Gravity.TOP
    tracks.forEachIndexed { i, track ->
        val card = activity.column()
        card.setPadding(0, 0, activity.dp(12), 0)
        if (activity.style.covers) card.addView(activity.picture(track.info.cover, 120))
        card.addView(activity.label(track.info.title, 14f).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, activity.dp(120), ViewGroup.LayoutParams.WRAP_CONTENT)
        card.addView(activity.label(track.info.artist, 12f, activity.style.hint).apply { maxLines = 1 }, activity.dp(120), ViewGroup.LayoutParams.WRAP_CONTENT)
        card.setOnClickListener { Player.play(tracks, i, name) }
        card.setOnLongClickListener {
            activity.trackMenu(track)
            true
        }
        line.addView(card)
    }
    add(HorizontalScrollView(activity).apply { addView(line) })
}

fun MainActivity.field(hintText: String, value: String = "", type: Int = InputType.TYPE_CLASS_TEXT) = EditText(this).apply {
    hint = hintText
    inputType = type
    setText(value)
    setTextColor(style.text)
    setHintTextColor(style.hint)
    backgroundTintList = ColorStateList.valueOf(style.accent)
}

fun MainActivity.spinner(values: List<String>, selected: String, change: (String) -> Unit) = Spinner(this).apply {
    adapter = ArrayAdapter(this@spinner, android.R.layout.simple_spinner_dropdown_item, values)
    setSelection(values.indexOf(selected).coerceAtLeast(0))
    onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
        override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
            if (values[position] != selected) change(values[position])
        }

        override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
    }
}

fun MainActivity.choose(title: String, options: List<Pair<String, () -> Unit>>) {
    AlertDialog.Builder(this)
        .setTitle(title)
        .setItems(options.map { it.first }.toTypedArray()) { _, i -> options[i].second() }
        .show()
}

fun MainActivity.ask(title: String, value: String = "", done: (String) -> Unit) {
    val input = field(title, value)
    AlertDialog.Builder(this)
        .setTitle(title)
        .setView(input)
        .setPositiveButton("ОК") { _, _ ->
            val result = input.text.toString().trim()
            if (result.isNotEmpty()) done(result)
        }
        .setNegativeButton("Отмена", null)
        .show()
}

fun MainActivity.confirm(message: String, done: () -> Unit) {
    AlertDialog.Builder(this)
        .setMessage(message)
        .setPositiveButton("Да") { _, _ -> done() }
        .setNegativeButton("Нет", null)
        .show()
}
