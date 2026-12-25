package com.example.musicplayer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.BitmapFactory
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder

class PlaybackService : Service() {
    companion object {
        var instance: PlaybackService? = null
    }

    private lateinit var session: MediaSession

    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            Player.pause()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Player.init(this)
        session = MediaSession(this, "player")
        session.setCallback(object : MediaSession.Callback() {
            override fun onPlay() = Player.resume()
            override fun onPause() = Player.pause()
            override fun onSkipToNext() = Player.next()
            override fun onSkipToPrevious() = Player.previous()
            override fun onSeekTo(pos: Long) = Player.seek(pos)
        })
        session.isActive = true
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel("play", "Воспроизведение", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        registerReceiver(noisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        instance = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        show()
        when (intent?.action) {
            "toggle" -> Player.toggle()
            "next" -> Player.next()
            "previous" -> Player.previous()
            "close" -> Player.stop()
        }
        if (Player.current == null) stopSelf()
        return START_NOT_STICKY
    }

    fun refresh() {
        if (Player.current != null) show()
    }

    private fun action(icon: Int, title: String, name: String): Notification.Action {
        val intent = Intent(this, PlaybackService::class.java).setAction(name)
        val pending = PendingIntent.getService(this, name.hashCode(), intent, PendingIntent.FLAG_IMMUTABLE)
        @Suppress("DEPRECATION")
        return Notification.Action.Builder(icon, title, pending).build()
    }

    private fun show() {
        val track = Player.current
        val cover = track?.info?.cover?.let { BitmapFactory.decodeFile(it) }
        session.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, track?.info?.title ?: "")
                .putString(MediaMetadata.METADATA_KEY_ARTIST, track?.info?.artist ?: "")
                .putLong(MediaMetadata.METADATA_KEY_DURATION, Player.duration)
                .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, cover)
                .build()
        )
        val state = if (Player.playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                        PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SEEK_TO
                )
                .setState(state, Player.position, if (Player.playing) 1f else 0f)
                .build()
        )
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        @Suppress("DEPRECATION")
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, "play") else Notification.Builder(this)
        val notification = builder
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(track?.info?.title ?: "Плеер")
            .setContentText(track?.info?.artist ?: "")
            .setLargeIcon(cover)
            .setContentIntent(open)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(action(android.R.drawable.ic_media_previous, "Назад", "previous"))
            .addAction(action(if (Player.playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play, "Пауза", "toggle"))
            .addAction(action(android.R.drawable.ic_media_next, "Дальше", "next"))
            .addAction(action(android.R.drawable.ic_menu_close_clear_cancel, "Закрыть", "close"))
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0, 1, 2))
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(1, notification)
        }
    }

    override fun onDestroy() {
        instance = null
        unregisterReceiver(noisy)
        session.release()
        super.onDestroy()
    }
}
