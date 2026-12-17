package com.minuevaapp.tv.player

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaFormat
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLivePlaybackSpeedControl
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.ui.PlayerView
import coil.Coil
import com.minuevaapp.tv.BuildConfig
import com.minuevaapp.tv.R

/**
 * Reproductor a pantalla completa con Media3 ExoPlayer:
 * - Variante `standard` (BuildConfig.FORCE_SOFTWARE_DECODER == false):
 *   Usa aceleración por hardware nativa (MediaCodecSelector.DEFAULT) con fallback automático a software,
 *   óptima para Xiaomi TV Box S y dispositivos Android TV estándar.
 * - Variante `fireos` (BuildConfig.FORCE_SOFTWARE_DECODER == true):
 *   Optimizada específicamente para Amazon Fire TV Stick de 1 GB de RAM (Fire OS 7 / MediaTek MT8695D),
 *   fijando directamente la decodificación por software multihilo (c2.android.* / OMX.google.*) con prioridad
 *   en tiempo real, rechazo estricto de OMX.MTK., selección preferente de pistas 720p (setMaxVideoSize(1280, 720)
 *   con setExceedVideoConstraintsIfNecessary(true)) y búfer de 16 MB en directo / 20 MB en VOD.
 */
@OptIn(UnstableApi::class)
class PlayerActivity : Activity() {

    private var player: ExoPlayer? = null
    private var playerListener: Player.Listener? = null
    private lateinit var playerView: PlayerView
    private lateinit var topControlsBar: LinearLayout
    private lateinit var reloadButton: Button
    private lateinit var statusOverlay: TextView

    private val mainHandler = Handler(Looper.getMainLooper())
    private var reconnectRunnable: Runnable? = null
    private var liveWatchdogRunnable: Runnable? = null
    private var progressSaveRunnable: Runnable? = null
    private var reconnectAttempts = 0
    private var isWaitingReconnect = false
    private var hasFatalReconnectFailure = false
    private var wasPausedByStop = false
    private var wasPlayingBeforeStop = false

    // Telemetría del watchdog para directos (detección de buffering colgado, congelación y tormenta de microcortes)
    private var bufferingStartedAtMs = 0L
    private var lastObservedPosMs = -1L
    private var lastPosAdvancedAtMs = 0L
    private var readyHealthySinceMs = 0L
    private val rebufferTimestamps = ArrayDeque<Long>()

    private var connectivityManager: ConnectivityManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private val prefs by lazy { applicationContext.getSharedPreferences("resume", MODE_PRIVATE) }
    private val url by lazy { intent.getStringExtra(EXTRA_URL).orEmpty() }
    private val candidateUrls by lazy { buildCandidateStreamUrls(url, isLive) }
    private var candidateIndex = 0
    private val streamTitle by lazy { intent.getStringExtra(EXTRA_TITLE).orEmpty() }
    private val isLive by lazy { intent.getBooleanExtra(EXTRA_LIVE, false) }
    private val streamType by lazy { intent.getStringExtra(EXTRA_STREAM_TYPE) ?: if (isLive) "live" else "movie" }
    private val streamId by lazy { intent.getStringExtra(EXTRA_STREAM_ID) }
    private val episodeId by lazy { intent.getStringExtra(EXTRA_EPISODE_ID) }

    private val progressKey: String by lazy {
        val sid = streamId?.takeIf { it.isNotBlank() }
        val eid = episodeId?.takeIf { it.isNotBlank() }
        when {
            eid != null && sid != null -> "series:$sid:ep:$eid"
            eid != null -> "episode:$eid"
            sid != null -> "$streamType:$sid"
            else -> url
        }
    }

    private var forceSoftwareDecoder = BuildConfig.FORCE_SOFTWARE_DECODER
    private var useHlsFallback = false

    private fun activeStreamUrl(): String =
        candidateUrls.getOrElse(candidateIndex) { url.trim() }

    private fun buildCandidateStreamUrls(originalUrl: String, live: Boolean): List<String> {
        val clean = originalUrl.trim()
        if (clean.isEmpty()) return emptyList()
        if (!live) return listOf(clean)
        val result = mutableListOf(clean)
        val lower = clean.substringBefore('?').lowercase()
        val alt = when {
            lower.endsWith(".ts") -> clean.replace(Regex("\\.ts(\\?.*)?$", RegexOption.IGNORE_CASE), ".m3u8$1")
            lower.endsWith(".m3u8") -> clean.replace(Regex("\\.m3u8(\\?.*)?$", RegexOption.IGNORE_CASE), ".ts$1")
            else -> null
        }
        if (!alt.isNullOrBlank() && alt !in result) {
            result.add(alt)
        }
        return result
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (url.isBlank()) {
            finish()
            return
        }

        // Liberar caché de bitmaps en RAM (Coil) al abrir el reproductor
        runCatching {
            Coil.imageLoader(applicationContext).memoryCache?.clear()
        }

        useHlsFallback = activeStreamUrl().substringBefore('?').endsWith(".m3u8", ignoreCase = true)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        applyImmersiveSystemBars()

        val density = resources.displayMetrics.density
        val padH = (14 * density).toInt()
        val padV = (8 * density).toInt()
        val margin = (18 * density).toInt()

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }

        playerView = (LayoutInflater.from(this).inflate(
            R.layout.activity_player_view,
            root,
            false
        ) as PlayerView).apply {
            keepScreenOn = true
            setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
            (videoSurfaceView as? SurfaceView)?.setZOrderMediaOverlay(false)
            setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { visibility ->
                topControlsBar.visibility = visibility
            })
        }

        val titleBadge = TextView(this).apply {
            text = if (isLive) "● EN DIRECTO  ·  $streamTitle" else streamTitle
            setTextColor(Color.WHITE)
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(padH, padV, padH, padV)
            background = createTranslucentGoldDrawable(focused = false, isPrimaryGold = false)
            visibility = if (streamTitle.isBlank()) View.GONE else View.VISIBLE
        }

        reloadButton = createOverlayButton(padH, padV).apply {
            text = "↻ Reconectar"
            setTextColor(0xFFE5C158.toInt())
            setOnClickListener {
                val pos = if (isLive) 0L else (player?.currentPosition ?: 0L)
                reconnectAttempts = 0
                candidateIndex = 0
                hasFatalReconnectFailure = false
                isWaitingReconnect = false
                hideStatusOverlay()
                initPlayer(startPositionMs = pos)
            }
        }

        statusOverlay = TextView(this).apply {
            setTextColor(0xFFE5C158.toInt())
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(padH, padV, padH, padV)
            background = createTranslucentGoldDrawable(focused = false, isPrimaryGold = false)
            visibility = View.GONE
        }

        topControlsBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(
                titleBadge,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = (12 * density).toInt()
                }
            )
            addView(
                reloadButton,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                )
            )
        }

        root.addView(
            playerView,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        )
        root.addView(
            topControlsBar,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.TOP
                setMargins(margin, margin, margin, margin)
            }
        )
        root.addView(
            statusOverlay,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                topMargin = margin + (54 * density).toInt()
            }
        )
        setContentView(root)

        registerNetworkRecoveryCallback()

        val initialPosMs = if (isLive) {
            0L
        } else {
            val savedProg = com.minuevaapp.tv.MiTVApp.instance.store.getPlaybackProgress(progressKey)
            when {
                savedProg != null -> savedProg.resumePositionMs
                else -> prefs.getLong(url, 0L)
            }
        }
        initPlayer(startPositionMs = initialPosMs)
        playerView.requestFocus()
    }

    private fun showStatusOverlay(message: String) {
        statusOverlay.text = message
        statusOverlay.visibility = View.VISIBLE
    }

    private fun hideStatusOverlay() {
        statusOverlay.visibility = View.GONE
    }

    private fun registerNetworkRecoveryCallback() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return
        runCatching {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            connectivityManager = cm
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    mainHandler.post {
                        if (isFinishing || isDestroyed) return@post
                        if (isLive && (isWaitingReconnect || hasFatalReconnectFailure)) {
                            reconnectAttempts = 0
                            hasFatalReconnectFailure = false
                            isWaitingReconnect = false
                            showStatusOverlay("↻ Red recuperada · Reconectando emisión…")
                            initPlayer(0L)
                        }
                    }
                }
            }
            cm.registerDefaultNetworkCallback(cb)
            networkCallback = cb
        }
    }

    private fun unregisterNetworkRecoveryCallback() {
        val cb = networkCallback ?: return
        networkCallback = null
        runCatching { connectivityManager?.unregisterNetworkCallback(cb) }
        connectivityManager = null
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        runCatching {
            Coil.imageLoader(applicationContext).memoryCache?.clear()
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        runCatching {
            Coil.imageLoader(applicationContext).memoryCache?.clear()
        }
    }

    private fun createTranslucentGoldDrawable(focused: Boolean, isPrimaryGold: Boolean): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 22f
            val bgColor = when {
                focused -> 0xEE124E31.toInt()
                isPrimaryGold -> 0xE60A3A22.toInt()
                else -> 0xCC0E1410.toInt()
            }
            setColor(bgColor)
            val strokeWidth = if (focused) 4 else 2
            val strokeColor = if (focused) 0xFFE5C158.toInt() else 0xB3D4AF37.toInt()
            setStroke(strokeWidth, strokeColor)
        }
    }

    private fun createOverlayButton(padH: Int, padV: Int): Button {
        return Button(this).apply {
            isAllCaps = false
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(padH, padV, padH, padV)
            isFocusable = true
            isFocusableInTouchMode = false
            background = createTranslucentGoldDrawable(focused = false, isPrimaryGold = true)
            setOnFocusChangeListener { _, hasFocus ->
                background = createTranslucentGoldDrawable(focused = hasFocus, isPrimaryGold = true)
            }
        }
    }

    private fun applyImmersiveSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    override fun onResume() {
        super.onResume()
        applyImmersiveSystemBars()
        if (wasPausedByStop) {
            wasPausedByStop = false
            if (isLive) {
                reconnectAttempts = 0
                hasFatalReconnectFailure = false
                initPlayer(0L)
            } else if (wasPlayingBeforeStop) {
                wasPlayingBeforeStop = false
                player?.play()
                startPeriodicProgressSaver()
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val p = player
        if (event.action == KeyEvent.ACTION_DOWN && p != null) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                    if (p.isPlaying) p.pause() else p.play()
                    playerView.showController()
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_PLAY -> {
                    p.play()
                    playerView.showController()
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                    p.pause()
                    playerView.showController()
                    return true
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                    if (!playerView.isControllerFullyVisible) {
                        playerView.showController()
                        return true
                    }
                }
                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (playerView.isControllerFullyVisible && !reloadButton.hasFocus() && currentFocus == null) {
                        reloadButton.requestFocus()
                        return true
                    }
                }
                KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                    if (!isLive && !playerView.isControllerFullyVisible) {
                        val dur = p.duration.takeIf { it > 0L && it != C.TIME_UNSET } ?: Long.MAX_VALUE
                        p.seekTo((p.currentPosition + 10_000L).coerceAtMost(dur))
                        playerView.showController()
                        return true
                    }
                }
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> {
                    if (!isLive && !playerView.isControllerFullyVisible) {
                        p.seekTo((p.currentPosition - 10_000L).coerceAtLeast(0L))
                        playerView.showController()
                        return true
                    }
                }
                KeyEvent.KEYCODE_BACK -> {
                    if (playerView.isControllerFullyVisible) {
                        playerView.hideController()
                        return true
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun cancelPendingCallbacks() {
        reconnectRunnable?.let { mainHandler.removeCallbacks(it) }
        reconnectRunnable = null
        liveWatchdogRunnable?.let { mainHandler.removeCallbacks(it) }
        liveWatchdogRunnable = null
        progressSaveRunnable?.let { mainHandler.removeCallbacks(it) }
        progressSaveRunnable = null
    }

    private fun startPeriodicProgressSaver() {
        progressSaveRunnable?.let { mainHandler.removeCallbacks(it) }
        if (isLive) return
        val task = object : Runnable {
            override fun run() {
                if (isFinishing || isDestroyed) return
                val p = player
                if (p != null && p.isPlaying) {
                    saveResumePosition(commitSync = false, notifyUi = false)
                }
                mainHandler.postDelayed(this, PERIODIC_PROGRESS_SAVE_MS)
            }
        }
        progressSaveRunnable = task
        mainHandler.postDelayed(task, PERIODIC_PROGRESS_SAVE_MS)
    }

    private fun resetWatchdogTelemetry() {
        val now = SystemClock.elapsedRealtime()
        bufferingStartedAtMs = 0L
        lastObservedPosMs = -1L
        lastPosAdvancedAtMs = now
        readyHealthySinceMs = 0L
        rebufferTimestamps.clear()
    }

    private fun startLiveWatchdog() {
        liveWatchdogRunnable?.let { mainHandler.removeCallbacks(it) }
        if (!isLive) return
        resetWatchdogTelemetry()
        val watchdog = object : Runnable {
            override fun run() {
                if (isFinishing || isDestroyed || isWaitingReconnect) return
                val p = player ?: return
                val now = SystemClock.elapsedRealtime()
                val state = p.playbackState

                if (p.playWhenReady) {
                    when (state) {
                        Player.STATE_BUFFERING -> {
                            readyHealthySinceMs = 0L
                            if (bufferingStartedAtMs == 0L) bufferingStartedAtMs = now
                            if (now - bufferingStartedAtMs >= BUFFERING_STALL_TIMEOUT_MS) {
                                scheduleReconnect(0L, "Stream bloqueado en buffering")
                                return
                            }
                        }
                        Player.STATE_READY -> {
                            bufferingStartedAtMs = 0L
                            val pos = p.currentPosition
                            if (lastObservedPosMs < 0L || pos != lastObservedPosMs) {
                                lastObservedPosMs = pos
                                lastPosAdvancedAtMs = now
                                if (readyHealthySinceMs == 0L) {
                                    readyHealthySinceMs = now
                                } else if (reconnectAttempts > 0 && now - readyHealthySinceMs >= HEALTHY_STABILITY_RESET_MS) {
                                    reconnectAttempts = 0
                                    hideStatusOverlay()
                                }
                            } else if (now - lastPosAdvancedAtMs >= FREEZE_STALL_TIMEOUT_MS) {
                                scheduleReconnect(0L, "Emisión congelada")
                                return
                            }
                        }
                        else -> Unit
                    }
                } else {
                    bufferingStartedAtMs = 0L
                    lastPosAdvancedAtMs = now
                }
                mainHandler.postDelayed(this, WATCHDOG_TICK_MS)
            }
        }
        liveWatchdogRunnable = watchdog
        mainHandler.postDelayed(watchdog, WATCHDOG_TICK_MS)
    }

    private fun stopLiveWatchdog() {
        liveWatchdogRunnable?.let { mainHandler.removeCallbacks(it) }
        liveWatchdogRunnable = null
    }

    private fun scheduleReconnect(resumePositionMs: Long, reason: String) {
        if (isFinishing || isDestroyed || isWaitingReconnect) return
        if (reconnectAttempts >= MAX_RECONNECT_ATTEMPTS) {
            hasFatalReconnectFailure = true
            stopLiveWatchdog()
            showStatusOverlay("⚠ $reason · Pulsa «Reconectar»")
            playerView.showController()
            return
        }
        reconnectAttempts++
        if (isLive && candidateUrls.size > 1 && reconnectAttempts % 2 == 0) {
            candidateIndex = (candidateIndex + 1) % candidateUrls.size
            useHlsFallback = activeStreamUrl().substringBefore('?').endsWith(".m3u8", ignoreCase = true)
        }
        val baseExp = (RECONNECT_BASE_DELAY_MS * (1L shl (reconnectAttempts - 1).coerceAtMost(4)))
            .coerceAtMost(RECONNECT_MAX_DELAY_MS)
        val jitter = ((baseExp * 0.1f) * (Math.random().toFloat() * 2f - 1f)).toLong()
        val delayMs = (baseExp + jitter).coerceAtLeast(1_000L)

        isWaitingReconnect = true
        hasFatalReconnectFailure = false
        showStatusOverlay("↻ Reconectando emisión ($reconnectAttempts/$MAX_RECONNECT_ATTEMPTS) en ${(delayMs / 1000.0).let { "%.1f".format(it) }}s…")
        cancelPendingCallbacks()
        val task = Runnable {
            isWaitingReconnect = false
            if (!isFinishing && !isDestroyed) {
                initPlayer(startPositionMs = if (isLive) 0L else resumePositionMs)
            }
        }
        reconnectRunnable = task
        mainHandler.postDelayed(task, delayMs)
    }

    private fun releasePlayer() {
        cancelPendingCallbacks()
        player?.let { p ->
            playerListener?.let { p.removeListener(it) }
            runCatching { p.stop() }
            runCatching { p.clearVideoSurface() }
            p.release()
        }
        playerListener = null
        player = null
    }

    /**
     * Renderizador de vídeo por software optimizado para Fire OS (BuildConfig.FORCE_SOFTWARE_DECODER == true):
     * - Rechaza de forma directa y definitiva los decodificadores hardware OMX.MTK. sin intentos fallidos.
     * - Prioriza los decodificadores de software multihilo de Android (c2.android.* seguido de OMX.google.*).
     * - Aplica prioridad de tiempo real (KEY_PRIORITY = 0), frecuencia máxima (KEY_OPERATING_RATE) y 4 hilos.
     */
    private inner class FireOsSoftwareVideoRenderer(
        context: Context,
        codecAdapterFactory: MediaCodecAdapter.Factory,
        mediaCodecSelector: MediaCodecSelector,
        allowedJoiningTimeMs: Long,
        enableDecoderFallback: Boolean,
        eventHandler: Handler,
        eventListener: VideoRendererEventListener,
        maxDroppedFramesToNotify: Int,
    ) : MediaCodecVideoRenderer(
        context,
        codecAdapterFactory,
        mediaCodecSelector,
        allowedJoiningTimeMs,
        enableDecoderFallback,
        eventHandler,
        eventListener,
        maxDroppedFramesToNotify,
    ) {
        override fun getDecoderInfos(
            mediaCodecSelector: MediaCodecSelector,
            format: Format,
            requiresSecureDecoder: Boolean,
        ): MutableList<MediaCodecInfo> {
            val mimeType = format.sampleMimeType
                ?: return super.getDecoderInfos(mediaCodecSelector, format, requiresSecureDecoder)
            val allInfos = MediaCodecUtil.getDecoderInfos(mimeType, requiresSecureDecoder, false)
            if (allInfos.isEmpty()) {
                return super.getDecoderInfos(mediaCodecSelector, format, requiresSecureDecoder)
            }
            val withoutMtk = allInfos.filterNot { info ->
                val name = info.name.lowercase()
                name.startsWith("omx.mtk.") || name.contains(".mtk.")
            }
            val swOnly = withoutMtk
                .filter { isSoftwareCodec(it) }
                .sortedBy { info -> if (info.name.lowercase().startsWith("c2.android.")) 0 else 1 }
            return when {
                swOnly.isNotEmpty() -> swOnly.toMutableList()
                withoutMtk.isNotEmpty() -> withoutMtk.toMutableList()
                else -> allInfos.toMutableList()
            }
        }

        @SuppressLint("InlinedApi")
        override fun getMediaFormat(
            format: Format,
            codecMimeType: String,
            codecMaxValues: CodecMaxValues,
            codecOperatingRate: Float,
            deviceNeedsNoPostProcessWorkaround: Boolean,
            tunnelingAudioSessionId: Int,
        ): MediaFormat {
            val mediaFormat = super.getMediaFormat(
                format,
                codecMimeType,
                codecMaxValues,
                codecOperatingRate,
                /* deviceNeedsNoPostProcessWorkaround = */ true,
                tunnelingAudioSessionId,
            )
            runCatching {
                mediaFormat.setInteger(MediaFormat.KEY_PRIORITY, 0)
                mediaFormat.setInteger(MediaFormat.KEY_OPERATING_RATE, Short.MAX_VALUE.toInt())
                mediaFormat.setInteger("threads", 4)
                mediaFormat.setInteger("vendor.android.media.swcodec.threads", 4)
                mediaFormat.setInteger("skip-loop-filter", 16)
            }
            return mediaFormat
        }
    }

    private fun initPlayer(startPositionMs: Long) {
        releasePlayer()

        val renderersFactory = if (BuildConfig.FORCE_SOFTWARE_DECODER) {
            // Variante fireos: usa directamente el decodificador por software multihilo sin pasar por OMX.MTK.
            val swCodecSelector = MediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
                val infos = MediaCodecUtil.getDecoderInfos(mimeType, requiresSecureDecoder, requiresTunnelingDecoder)
                val withoutMtk = infos.filterNot { info ->
                    val codecName = info.name.lowercase()
                    codecName.startsWith("omx.mtk.") || codecName.contains(".mtk.")
                }
                val swOnly = withoutMtk
                    .filter { isSoftwareCodec(it) }
                    .sortedBy { info -> if (info.name.lowercase().startsWith("c2.android.")) 0 else 1 }
                when {
                    swOnly.isNotEmpty() -> swOnly
                    withoutMtk.isNotEmpty() -> withoutMtk
                    else -> infos
                }
            }
            object : DefaultRenderersFactory(applicationContext) {
                override fun buildVideoRenderers(
                    context: Context,
                    extensionRendererMode: Int,
                    mediaCodecSelector: MediaCodecSelector,
                    enableDecoderFallback: Boolean,
                    eventHandler: Handler,
                    eventListener: VideoRendererEventListener,
                    allowedVideoJoiningTimeMs: Long,
                    out: ArrayList<Renderer>,
                ) {
                    out.add(
                        FireOsSoftwareVideoRenderer(
                            context = context,
                            codecAdapterFactory = codecAdapterFactory,
                            mediaCodecSelector = swCodecSelector,
                            allowedJoiningTimeMs = allowedVideoJoiningTimeMs,
                            enableDecoderFallback = enableDecoderFallback,
                            eventHandler = eventHandler,
                            eventListener = eventListener,
                            maxDroppedFramesToNotify = MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY,
                        )
                    )
                }
            }
                .setEnableDecoderFallback(true)
                .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
                .setAllowedVideoJoiningTimeMs(5_000L)
                .forceDisableMediaCodecAsynchronousQueueing()
                .setMediaCodecSelector(swCodecSelector)
        } else {
            // Variante standard intacta: aceleración por hardware normal (MediaCodecSelector.DEFAULT)
            DefaultRenderersFactory(applicationContext)
                .setEnableDecoderFallback(true)
                .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
                .setAllowedVideoJoiningTimeMs(5_000L)
                .forceDisableMediaCodecAsynchronousQueueing()
                .apply {
                    if (forceSoftwareDecoder) {
                        val swSelector = MediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
                            val infos = MediaCodecUtil.getDecoderInfos(mimeType, requiresSecureDecoder, requiresTunnelingDecoder)
                            val swOnly = infos.filter { isSoftwareCodec(it) }
                            swOnly.ifEmpty { infos }
                        }
                        setMediaCodecSelector(swSelector)
                    } else {
                        setMediaCodecSelector(MediaCodecSelector.DEFAULT)
                    }
                }
        }

        val trackSelector = DefaultTrackSelector(applicationContext).apply {
            val paramsBuilder = buildUponParameters()
                .setExceedRendererCapabilitiesIfNecessary(true)
                .setExceedVideoConstraintsIfNecessary(true)
                .setExceedAudioConstraintsIfNecessary(true)
                .setTunnelingEnabled(false)
            if (BuildConfig.FORCE_SOFTWARE_DECODER) {
                // En fireos, elige siempre la pista 720p automáticamente en streams adaptativos
                paramsBuilder.setMaxVideoSize(1280, 720)
            }
            setParameters(paramsBuilder)
        }

        val httpDataSourceFactory = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setKeepPostFor302Redirects(true)
            .setConnectTimeoutMs(10_000)
            .setReadTimeoutMs(12_000)
            .setUserAgent("VLC/3.0.20 LibVLC/3.0.20")
            .setDefaultRequestProperties(mapOf("Connection" to "keep-alive"))

        val dataSourceFactory = DefaultDataSource.Factory(applicationContext, httpDataSourceFactory)
        val errorHandlingPolicy = DefaultLoadErrorHandlingPolicy(/* minimumLoadableRetryCount = */ 4)

        val extractorsFactory = DefaultExtractorsFactory()
            .setConstantBitrateSeekingEnabled(true)
            .setTsExtractorFlags(
                DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or
                    DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS
            )

        val progressiveFactory = ProgressiveMediaSource.Factory(dataSourceFactory, extractorsFactory)
            .setLoadErrorHandlingPolicy(errorHandlingPolicy)

        val mediaSourceFactory: MediaSource.Factory = if (useHlsFallback) {
            HlsMediaSource.Factory(dataSourceFactory)
                .setAllowChunklessPreparation(true)
                .setLoadErrorHandlingPolicy(errorHandlingPolicy)
        } else {
            progressiveFactory
        }

        val loadControl = if (BuildConfig.FORCE_SOFTWARE_DECODER) {
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(
                    /* minBufferMs = */ if (isLive) 8_000 else 12_000,
                    /* maxBufferMs = */ if (isLive) 16_000 else 22_000,
                    /* bufferForPlaybackMs = */ 2_000,
                    /* bufferForPlaybackAfterRebufferMs = */ 4_000,
                )
                .setPrioritizeTimeOverSizeThresholds(true)
                .setTargetBufferBytes(if (isLive) 12 * 1024 * 1024 else 18 * 1024 * 1024)
                .setBackBuffer(0, false)
                .build()
        } else {
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(
                    /* minBufferMs = */ if (isLive) 12_000 else 15_000,
                    /* maxBufferMs = */ if (isLive) 25_000 else 30_000,
                    /* bufferForPlaybackMs = */ 2_000,
                    /* bufferForPlaybackAfterRebufferMs = */ 4_000,
                )
                .setPrioritizeTimeOverSizeThresholds(true)
                .setTargetBufferBytes(if (isLive) 20 * 1024 * 1024 else 28 * 1024 * 1024)
                .setBackBuffer(0, false)
                .build()
        }

        val streamUri = activeStreamUrl()
        val mediaItem = MediaItem.Builder()
            .setUri(streamUri)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(streamTitle).build())
            .build()

        val mediaSource = mediaSourceFactory.createMediaSource(mediaItem)

        val audioAttrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        val playerBuilder = ExoPlayer.Builder(applicationContext, renderersFactory)
            .setTrackSelector(trackSelector)
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(loadControl)
            .setAudioAttributes(audioAttrs, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)

        if (isLive) {
            playerBuilder.setLivePlaybackSpeedControl(
                DefaultLivePlaybackSpeedControl.Builder()
                    .setFallbackMaxPlaybackSpeed(1.04f)
                    .setFallbackMinPlaybackSpeed(0.97f)
                    .build()
            )
        }

        player = playerBuilder
            .build()
            .also { p ->
                playerView.player = p
                val listener = object : Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        if (isPlaying) {
                            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                            playerView.keepScreenOn = true
                        } else if (!isLive) {
                            // Ahorro de batería en móvil cuando un vídeo VOD queda en pausa
                            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                            playerView.keepScreenOn = false
                            saveResumePosition(commitSync = false, notifyUi = true)
                        }
                    }

                    override fun onPlaybackStateChanged(playbackState: Int) {
                        val now = SystemClock.elapsedRealtime()
                        when (playbackState) {
                            Player.STATE_READY -> {
                                bufferingStartedAtMs = 0L
                                lastObservedPosMs = p.currentPosition
                                lastPosAdvancedAtMs = now
                                if (readyHealthySinceMs == 0L) readyHealthySinceMs = now
                                hasFatalReconnectFailure = false
                                hideStatusOverlay()
                            }
                            Player.STATE_BUFFERING -> {
                                readyHealthySinceMs = 0L
                                if (bufferingStartedAtMs == 0L) bufferingStartedAtMs = now
                                if (isLive && p.playWhenReady) {
                                    rebufferTimestamps.addLast(now)
                                    while (rebufferTimestamps.isNotEmpty() && now - rebufferTimestamps.first() > REBUFFER_STORM_WINDOW_MS) {
                                        rebufferTimestamps.removeFirst()
                                    }
                                    if (rebufferTimestamps.size >= REBUFFER_STORM_THRESHOLD) {
                                        rebufferTimestamps.clear()
                                        scheduleReconnect(0L, "Microcortes frecuentes")
                                    }
                                }
                            }
                            Player.STATE_ENDED -> {
                                bufferingStartedAtMs = 0L
                                if (isLive) {
                                    scheduleReconnect(0L, "Corte de emisión")
                                } else {
                                    saveResumePosition(commitSync = true, notifyUi = true)
                                }
                            }
                            else -> {
                                bufferingStartedAtMs = 0L
                            }
                        }
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        bufferingStartedAtMs = 0L
                        val currentPos = p.currentPosition

                        // 1. Si estaba en modo HLS y dio error de manifiesto, volver a ProgressiveMediaSource
                        if ((error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ||
                                error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED) &&
                            useHlsFallback
                        ) {
                            useHlsFallback = false
                            initPlayer(startPositionMs = currentPos)
                            return
                        }

                        // 2. Si ProgressiveMediaSource detecta que la respuesta es un manifiesto M3U8 de texto
                        if (!useHlsFallback && (
                                error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
                                    error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED
                                )
                        ) {
                            useHlsFallback = true
                            initPlayer(startPositionMs = currentPos)
                            return
                        }

                        // 3. Fallback automático de códec Hardware -> Software en variante standard
                        val isCodecError = error.errorCode in listOf(
                            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                            PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
                            PlaybackException.ERROR_CODE_DECODING_FAILED,
                            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
                            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
                        )
                        if (isCodecError && !forceSoftwareDecoder) {
                            forceSoftwareDecoder = true
                            initPlayer(startPositionMs = currentPos)
                            return
                        }

                        // 4. Errores de red o corte de stream -> reconexión automática con backoff exponencial
                        val isNetworkOrSourceError = isLive || error.errorCode in listOf(
                            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
                            PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
                            PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
                            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                            PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW,
                            PlaybackException.ERROR_CODE_TIMEOUT,
                        )
                        if (isNetworkOrSourceError) {
                            scheduleReconnect(currentPos, error.errorCodeName)
                        } else {
                            showStatusOverlay("⚠ Error de reproducción (${error.errorCodeName})")
                        }
                    }
                }
                playerListener = listener
                p.addListener(listener)
                p.setMediaSource(mediaSource)
                if (!isLive && startPositionMs > 0L) p.seekTo(startPositionMs)
                p.prepare()
                p.playWhenReady = true
                startPeriodicProgressSaver()
                startLiveWatchdog()
            }
    }

    private fun isSoftwareCodec(info: MediaCodecInfo): Boolean {
        val name = info.name.lowercase()
        return info.softwareOnly ||
            !info.hardwareAccelerated ||
            name.startsWith("omx.google.") ||
            name.startsWith("c2.android.") ||
            name.contains(".sw.")
    }

    private fun saveResumePosition(commitSync: Boolean = true, notifyUi: Boolean = true) {
        player?.let { p ->
            if (!isLive && url.isNotBlank()) {
                val pos = p.currentPosition.coerceAtLeast(0L)
                val dur = p.duration.takeIf { it > 0L && it != C.TIME_UNSET } ?: 0L
                val nearEnd = dur > 0L && pos > dur - 30_000
                prefs.edit().putLong(url, if (nearEnd) 0L else pos).apply()
                if (pos > 0L || dur > 0L) {
                    com.minuevaapp.tv.MiTVApp.instance.store.savePlaybackProgress(
                        id = progressKey,
                        positionMs = pos,
                        durationMs = dur,
                        commitSync = commitSync,
                        notifyUi = notifyUi,
                    )
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        cancelPendingCallbacks()
        wasPausedByStop = true
        wasPlayingBeforeStop = player?.isPlaying == true || player?.playWhenReady == true
        saveResumePosition(commitSync = true, notifyUi = true)
        if (isLive) {
            releasePlayer()
        } else {
            player?.pause()
        }
    }

    override fun onDestroy() {
        unregisterNetworkRecoveryCallback()
        saveResumePosition(commitSync = true, notifyUi = true)
        playerView.player = null
        releasePlayer()
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_URL = "url"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_LIVE = "live"
        private const val EXTRA_STREAM_TYPE = "stream_type"
        private const val EXTRA_STREAM_ID = "stream_id"
        private const val EXTRA_EPISODE_ID = "episode_id"
        private const val MAX_RECONNECT_ATTEMPTS = 8
        private const val RECONNECT_BASE_DELAY_MS = 1_500L
        private const val RECONNECT_MAX_DELAY_MS = 20_000L
        private const val PERIODIC_PROGRESS_SAVE_MS = 10_000L
        private const val WATCHDOG_TICK_MS = 2_000L
        private const val BUFFERING_STALL_TIMEOUT_MS = 12_000L
        private const val FREEZE_STALL_TIMEOUT_MS = 10_000L
        private const val HEALTHY_STABILITY_RESET_MS = 10_000L
        private const val REBUFFER_STORM_WINDOW_MS = 30_000L
        private const val REBUFFER_STORM_THRESHOLD = 4

        fun start(
            ctx: Context,
            url: String,
            title: String?,
            live: Boolean = false,
            streamType: String? = null,
            streamId: String? = null,
            episodeId: String? = null,
        ) {
            val resolvedType = streamType ?: if (live) "live" else "movie"
            if (!streamId.isNullOrBlank()) {
                com.minuevaapp.tv.MiTVApp.instance.store.addRecentlyViewed(
                    type = resolvedType,
                    id = streamId,
                    notifyUi = false,
                )
            }
            ctx.startActivity(
                Intent(ctx, PlayerActivity::class.java)
                    .putExtra(EXTRA_URL, url)
                    .putExtra(EXTRA_TITLE, title)
                    .putExtra(EXTRA_LIVE, live)
                    .putExtra(EXTRA_STREAM_TYPE, resolvedType)
                    .putExtra(EXTRA_STREAM_ID, streamId)
                    .putExtra(EXTRA_EPISODE_ID, episodeId)
            )
        }
    }
}
