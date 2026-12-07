package com.alden.campip

import android.annotation.SuppressLint
import androidx.annotation.OptIn
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.os.PowerManager
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.media.audiofx.LoudnessEnhancer
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.TextureView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import kotlin.math.log10
import kotlin.math.roundToInt

/**
 * Keeps the HTTP control port open and, when asked, floats a camera window over whatever
 * app is on screen. The camera sound is mixed with the TV sound: the player never takes
 * audio focus, so the app underneath keeps playing.
 */
@OptIn(UnstableApi::class)
class OverlayService : Service() {

    private val main = Handler(Looper.getMainLooper())
    private lateinit var prefs: Prefs
    private lateinit var wm: WindowManager
    private var server: ControlServer? = null

    private var root: FrameLayout? = null
    private var titleView: TextView? = null
    private var statsView: TextView? = null
    private var volumeView: TextView? = null
    private var connectingView: TextView? = null
    private var lastPos = -1L
    private var lastProgressAt = 0L
    private var notReadySince = 0L

    /**
     * TV off -> drop the stream (it would be stale or dead on wake). TV on -> if the window
     * was open, reopen it with a FRESH connection, so it is never a frozen picture.
     */
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                Intent.ACTION_SCREEN_OFF -> if (isShowing()) hide(remember = false)
                Intent.ACTION_SCREEN_ON -> if (prefs.wantShowing && !isShowing()) show(remember = false)
            }
        }
    }
    private var player: ExoPlayer? = null
    private var enhancer: LoudnessEnhancer? = null
    private var videoAspect = 3f / 4f // height / width; corrected once the stream reports its size
    private var videoSize = ""
    private var speed = 1f
    private var restartPending = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        goForeground()
        server = ControlServer(Prefs.CONTROL_PORT, this).also { it.start() }
        instance = this
        registerReceiver(screenReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON)
        })
        // After a reboot or a crash: bring the window back if it was open.
        val interactive = (getSystemService(POWER_SERVICE) as PowerManager).isInteractive
        if (prefs.wantShowing && interactive) main.postDelayed({ show(remember = false) }, 1500)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        goForeground()
        when (intent?.action) {
            ACTION_SHOW -> show()
            ACTION_HIDE -> hide()
            ACTION_TOGGLE -> toggle()
            ACTION_APPLY -> applySettings()
            ACTION_VOLUME -> showVolume()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(screenReceiver) }
        hide(remember = false)
        server?.stop()
        instance = null
        super.onDestroy()
    }

    // ---- public API (always call on the main thread) ----

    fun isShowing() = root != null

    fun toggle() = if (isShowing()) hide() else show()

    /** [remember] = this was the user's choice, so restore it after TV off/on and reboots. */
    fun show(remember: Boolean = true) {
        if (remember) prefs.wantShowing = true
        if (isShowing()) return
        if (!Settings.canDrawOverlays(this)) {
            Log.w(TAG, "No overlay permission: grant 'Display over other apps' first")
            return
        }
        buildWindow()
        startPlayer()
        main.post(watchdog)
    }

    fun hide(remember: Boolean = true) {
        if (remember) prefs.wantShowing = false
        main.removeCallbacks(watchdog)
        stopPlayer()
        root?.let { runCatching { wm.removeView(it) } }
        main.removeCallbacks(hideVolume)
        root = null; titleView = null; statsView = null; volumeView = null; connectingView = null
    }

    /** Re-read settings and apply them to a window that is already open. */
    fun applySettings() {
        applyVolume()
        titleView?.text = prefs.title
        titleView?.visibility = if (prefs.title.isBlank()) View.GONE else View.VISIBLE
        statsView?.visibility = if (prefs.showStats) View.VISIBLE else View.GONE
        root?.let { wm.updateViewLayout(it, layoutParams()) }
    }

    /** Show the camera sound level on the window for a few seconds (volume mode). */
    @SuppressLint("SetTextI18n")
    fun showVolume(seconds: Long = 4) {
        if (!isShowing()) show()
        val v = volumeView ?: return
        v.text = "Camera sound  ◀  ${prefs.volumePct}%  ▶"
        v.visibility = View.VISIBLE
        main.removeCallbacks(hideVolume)
        main.postDelayed(hideVolume, seconds * 1000)
    }

    fun hideVolumeNow() { main.removeCallbacks(hideVolume); hideVolume.run() }

    fun changeVolume(deltaPct: Int) {
        prefs.volumePct += deltaPct
        applyVolume()
        showVolume()
    }

    private val hideVolume = Runnable {
        volumeView?.visibility = View.GONE
        KeyService.volumeModeEnded()
    }

    /** Restart the stream, e.g. after the URL changed. */
    fun restartStream() {
        if (!isShowing()) return
        stopPlayer(); startPlayer()
    }

    fun status(): String {
        val p = player
        return "{\"showing\":${isShowing()},\"volume\":${prefs.volumePct},\"size\":${prefs.size}," +
            "\"corner\":${prefs.corner},\"bufferMs\":${p?.totalBufferedDuration ?: -1}," +
            "\"speed\":$speed,\"video\":\"$videoSize\",\"state\":\"${stateName(p?.playbackState)}\"}"
    }

    // ---- window ----

    @SuppressLint("SetTextI18n")
    private fun buildWindow() {
        val frame = FrameLayout(this)
        frame.background = GradientDrawable().apply {
            setColor(Color.BLACK); cornerRadius = 12f; setStroke(3, 0xCCFFFFFF.toInt())
        }
        frame.setPadding(3, 3, 3, 3)
        // TextureView, not SurfaceView: on this Amlogic box a SurfaceView goes to the hardware video
        // plane, which the TV draws UNDER other apps (sound but black window). TextureView is composed
        // into our own window, so it is always on top.
        frame.addView(TextureView(this), FrameLayout.LayoutParams(-1, -1))

        val title = TextView(this).apply {
            text = prefs.title; setTextColor(Color.WHITE); textSize = 14f
            setShadowLayer(4f, 0f, 0f, Color.BLACK); setPadding(14, 8, 14, 8)
            visibility = if (prefs.title.isBlank()) View.GONE else View.VISIBLE
        }
        frame.addView(title, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START))

        val stats = TextView(this).apply {
            setTextColor(0xFFB0FFB0.toInt()); textSize = 11f; text = "connecting…"
            setShadowLayer(4f, 0f, 0f, Color.BLACK); setPadding(14, 6, 14, 8)
            visibility = if (prefs.showStats) View.VISIBLE else View.GONE
        }
        frame.addView(stats, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START))

        val vol = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 16f; gravity = Gravity.CENTER
            setBackgroundColor(0xB0000000.toInt()); setPadding(10, 10, 10, 10)
            visibility = View.GONE
        }
        frame.addView(vol, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))

        val connecting = TextView(this).apply {
            text = "Connecting…"; setTextColor(Color.WHITE); textSize = 15f; gravity = Gravity.CENTER
            setShadowLayer(4f, 0f, 0f, Color.BLACK)
        }
        frame.addView(connecting, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        connectingView = connecting

        wm.addView(frame, layoutParams())
        root = frame; titleView = title; statsView = stats; volumeView = vol
    }

    private fun layoutParams(): WindowManager.LayoutParams {
        val screenW = resources.displayMetrics.widthPixels
        val w = (screenW * Prefs.SIZES[prefs.size]).roundToInt()
        val h = (w * videoAspect).roundToInt()
        return WindowManager.LayoutParams(
            w, h,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // Never take focus: the remote keeps controlling the app underneath.
            // Deliberately NOT FLAG_NOT_TOUCHABLE: since Android 12 the system caps a
            // touch-through overlay at 80 % opacity, which makes the picture see-through.
            // (Touches outside the window still go to the app below.)
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = when (prefs.corner) {
                0 -> Gravity.TOP or Gravity.START
                1 -> Gravity.TOP or Gravity.END
                2 -> Gravity.BOTTOM or Gravity.START
                else -> Gravity.BOTTOM or Gravity.END
            }
            x = (screenW * 0.025f).roundToInt(); y = x
            alpha = 1f
        }
    }

    // ---- player ----

    private fun startPlayer() {
        val surface = (root?.getChildAt(0) as? TextureView) ?: return
        val loadControl = DefaultLoadControl.Builder()
            // Start drawing as soon as ~one frame is in; keep only a small cushion.
            .setBufferDurationsMs(500, 3000, 50, 150)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()
        val am = getSystemService(AUDIO_SERVICE) as AudioManager
        val sessionId = am.generateAudioSessionId()

        val p = ExoPlayer.Builder(this, DefaultRenderersFactory(this))
            .setLoadControl(loadControl)
            // handleAudioFocus = false: do NOT ask the TV app to pause or duck; both sounds mix.
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                    .build(),
                false
            )
            .setHandleAudioBecomingNoisy(false)
            // Never let the camera's 25 fps ask the TV to switch display refresh rate.
            .setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        p.setAudioSessionId(sessionId)
        p.setVideoTextureView(surface)
        p.addListener(object : Player.Listener {
            override fun onVideoSizeChanged(size: VideoSize) {
                if (size.width > 0 && size.height > 0) {
                    videoSize = "${size.width}x${size.height}"
                    videoAspect = size.height.toFloat() / size.width
                    root?.let { wm.updateViewLayout(it, layoutParams()) }
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                Log.w(TAG, "Playback error: ${error.errorCodeName}", error)
                statsView?.text = "reconnecting… (${error.errorCodeName})"
                connectingView?.apply { text = "Reconnecting…"; visibility = View.VISIBLE }
                scheduleRestart()
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) scheduleRestart()
            }
        })

        val url = prefs.url
        if (url.isBlank()) {
            connectingView?.apply { text = "No camera set.\nOpen Camera Overlay and enter the stream address."; visibility = View.VISIBLE }
            p.release()
            return
        }
        val item = MediaItem.fromUri(url)
        if (url.startsWith("rtsp", ignoreCase = true)) {
            p.setMediaSource(
                RtspMediaSource.Factory()
                    .setForceUseRtpTcp(true) // Wi-Fi box: TCP avoids smeared frames from lost UDP packets
                    .setTimeoutMs(8000)
                    .createMediaSource(item)
            )
        } else {
            p.setMediaSource(DefaultMediaSourceFactory(this).createMediaSource(item))
        }
        player = p
        speed = 1f
        lastPos = -1L; lastProgressAt = android.os.SystemClock.elapsedRealtime(); notReadySince = 0L
        createEnhancer(sessionId)
        applyVolume()
        p.prepare()
        p.playWhenReady = true
    }

    private fun stopPlayer() {
        enhancer?.release(); enhancer = null
        player?.release(); player = null
    }

    private fun restartNow() {
        if (!isShowing()) return
        connectingView?.apply { text = "Reconnecting…"; visibility = View.VISIBLE }
        stopPlayer(); startPlayer()
    }

    private fun scheduleRestart() {
        if (restartPending || !isShowing()) return
        restartPending = true
        main.postDelayed({
            restartPending = false
            if (isShowing()) { stopPlayer(); startPlayer() }
        }, 2000)
    }

    private fun createEnhancer(sessionId: Int) {
        enhancer = runCatching { LoudnessEnhancer(sessionId) }
            .onFailure { Log.w(TAG, "LoudnessEnhancer unavailable; volume capped at 100%", it) }
            .getOrNull()
    }

    private fun applyVolume() {
        val pct = prefs.volumePct
        player?.volume = (pct.coerceAtMost(100)) / 100f
        enhancer?.let { e ->
            if (pct > 100) {
                // millibels: 200% = +6 dB = 600 mB
                e.setTargetGain((2000 * log10(pct / 100.0)).roundToInt())
                e.enabled = true
            } else {
                e.enabled = false
            }
        }
    }

    /**
     * Delay control. A Wi-Fi hiccup makes frames pile up in the buffer, and a live player
     * never gets that time back on its own. When the buffer is above target we play slightly
     * faster (pitch is preserved) until it drains; if it gets far behind we reconnect.
     */
    private val watchdog = object : Runnable {
        @SuppressLint("SetTextI18n")
        override fun run() {
            val p = player
            val now = android.os.SystemClock.elapsedRealtime()
            if (p != null) {
                // Freeze guard: a live picture must keep moving. If it has not for 4 s, or the
                // player has been stuck connecting for 12 s, start over with a new connection.
                var live = false
                if (p.playbackState == Player.STATE_READY) {
                    notReadySince = 0L
                    val pos = p.currentPosition
                    if (pos != lastPos) { lastPos = pos; lastProgressAt = now }
                    live = now - lastProgressAt < 1500
                    if (now - lastProgressAt > 4000) { Log.w(TAG, "picture frozen, reconnecting"); restartNow() }
                } else {
                    if (notReadySince == 0L) notReadySince = now
                    else if (now - notReadySince > 12000) { Log.w(TAG, "stuck connecting, retrying"); restartNow() }
                }
                connectingView?.visibility = if (live) View.GONE else View.VISIBLE
            }
            if (p != null && p.playbackState == Player.STATE_READY) {
                val buf = p.totalBufferedDuration
                val target = prefs.targetDelayMs
                val want = when {
                    buf > 4000 -> { scheduleRestart(); 1f }
                    buf > target + 600 -> 1.25f
                    buf > target + 150 -> 1.08f
                    buf < target -> 1f
                    else -> speed // hysteresis band: keep what we have
                }
                if (want != speed) {
                    speed = want
                    p.playbackParameters = PlaybackParameters(want)
                }
                statsView?.text = "buffer ${buf} ms · ${"%.2f".format(speed)}× · $videoSize · vol ${prefs.volumePct}%"
            } else if (p != null) {
                statsView?.text = stateName(p.playbackState) + "…"
            }
            main.postDelayed(this, 500)
        }
    }

    // ---- foreground plumbing ----

    private fun goForeground() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Camera overlay", NotificationManager.IMPORTANCE_LOW)
        )
        val n = Notification.Builder(this, CHANNEL)
            .setContentTitle("Camera overlay ready")
            .setSmallIcon(R.drawable.ic_notify)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(1, n)
        }
    }

    companion object {
        private const val TAG = "CamPip"
        private const val CHANNEL = "overlay"
        const val ACTION_SHOW = "com.alden.campip.SHOW"
        const val ACTION_HIDE = "com.alden.campip.HIDE"
        const val ACTION_TOGGLE = "com.alden.campip.TOGGLE"
        const val ACTION_APPLY = "com.alden.campip.APPLY"
        const val ACTION_VOLUME = "com.alden.campip.VOLUME"

        @Volatile
        var instance: OverlayService? = null
            private set

        fun send(context: Context, action: String?) {
            val i = Intent(context, OverlayService::class.java).setAction(action)
            context.startForegroundService(i)
        }

        private fun stateName(s: Int?) = when (s) {
            Player.STATE_IDLE -> "idle"
            Player.STATE_BUFFERING -> "buffering"
            Player.STATE_READY -> "playing"
            Player.STATE_ENDED -> "ended"
            else -> "off"
        }
    }
}
