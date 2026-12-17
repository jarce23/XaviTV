package com.minuevaapp.tv.desktop

import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.*
import com.minuevaapp.tv.data.Series
import com.minuevaapp.tv.data.VodStream
import com.minuevaapp.tv.player.ActiveDesktopPlayerBridge
import com.minuevaapp.tv.player.DesktopFullscreenController
import com.minuevaapp.tv.player.DesktopPlayerScreen
import com.minuevaapp.tv.player.VlcRuntimeManager
import com.minuevaapp.tv.ui.*
import com.minuevaapp.tv.ui.theme.MiTVTheme
import java.awt.Dimension
import java.awt.KeyEventDispatcher
import java.awt.KeyboardFocusManager
import java.awt.event.KeyEvent as AwtKeyEvent
import javax.swing.SwingUtilities
import javax.swing.text.JTextComponent

sealed class DesktopScreen {
    data object Playlists : DesktopScreen()
    data object Home : DesktopScreen()
    data class Catalog(val kind: CatalogKind) : DesktopScreen()
    data class MovieDetail(val movie: VodStream) : DesktopScreen()
    data class SeriesDetail(val series: Series) : DesktopScreen()
    data object Search : DesktopScreen()
    data class Player(
        val url: String,
        val title: String,
        val subtitle: String = "",
        val streamType: String = "live",
        val resumeKey: String = ""
    ) : DesktopScreen()
}

fun main() {
    // Propiedades de aceleración gráfica Direct3D y red para Windows Desktop
    System.setProperty(
        "http.agent",
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
    )
    System.setProperty("sun.java2d.d3d", "true")
    System.setProperty("compose.interop.blending", "true")

    application {
        val appState = remember { DesktopAppState() }
        val windowState = rememberWindowState(
            placement = WindowPlacement.Floating,
            position = WindowPosition.Aligned(Alignment.Center),
            size = DpSize(1280.dp, 800.dp)
        )
        val fullscreenController = remember { DesktopFullscreenController() }
        var isFullscreen by remember { mutableStateOf(false) }

        // Arranque instantáneo: renderiza directamente la pantalla principal sin bloquear el hilo UI
        val stack = remember {
            mutableStateListOf<DesktopScreen>(DesktopScreen.Home)
        }

        // Inicialización de base de datos local y precarga M3U (TDTChannels) en segundo plano (Dispatchers.IO)
        LaunchedEffect(Unit) {
            appState.initializeInBackground()
        }

        fun navigate(screen: DesktopScreen) {
            stack.add(screen)
        }

        fun popBack(): Boolean {
            return if (stack.size > 1) {
                stack.removeAt(stack.lastIndex)
                true
            } else {
                false
            }
        }

        var windowRef by remember { mutableStateOf<androidx.compose.ui.awt.ComposeWindow?>(null) }

        fun setFullscreen(enable: Boolean) {
            val win = windowRef ?: return
            val applyAction = {
                isFullscreen = fullscreenController.setFullscreen(win, enable, windowState)
            }
            if (SwingUtilities.isEventDispatchThread()) {
                applyAction()
            } else {
                SwingUtilities.invokeLater(applyAction)
            }
        }

        fun toggleFullscreen() {
            setFullscreen(!isFullscreen)
        }

        Window(
            onCloseRequest = {
                if (isFullscreen) {
                    setFullscreen(false)
                }
                ActiveDesktopPlayerBridge.shortcuts?.onSaveBeforeExit?.invoke()
                appState.store.flushPendingSavesSync()
                VlcRuntimeManager.shutdown()
                exitApplication()
            },
            state = windowState,
            title = "XaviTV",
            icon = painterResource("app_logo.png"),
        ) {
            LaunchedEffect(window) {
                windowRef = window
                window.minimumSize = Dimension(960, 620)
            }

            DisposableEffect(window) {
                val dispatcher = KeyEventDispatcher { e ->
                    if (e.id != AwtKeyEvent.KEY_PRESSED) return@KeyEventDispatcher false
                    val kfm = KeyboardFocusManager.getCurrentKeyboardFocusManager()
                    if (kfm.activeWindow !== window) return@KeyEventDispatcher false

                    val isPlayerActive = stack.lastOrNull() is DesktopScreen.Player
                    val focusInText = kfm.focusOwner is JTextComponent

                    when (e.keyCode) {
                        AwtKeyEvent.VK_F11 -> {
                            toggleFullscreen()
                            true
                        }
                        AwtKeyEvent.VK_ESCAPE -> {
                            if (isFullscreen) {
                                setFullscreen(false)
                                true
                            } else if (popBack()) {
                                true
                            } else {
                                false
                            }
                        }
                        AwtKeyEvent.VK_SPACE -> {
                            if (isPlayerActive && !focusInText) {
                                ActiveDesktopPlayerBridge.shortcuts?.onTogglePlayPause?.invoke()
                                true
                            } else {
                                false
                            }
                        }
                        AwtKeyEvent.VK_LEFT -> {
                            if (isPlayerActive && !focusInText) {
                                ActiveDesktopPlayerBridge.shortcuts?.onSeekByMs?.invoke(-10_000L)
                                true
                            } else {
                                false
                            }
                        }
                        AwtKeyEvent.VK_RIGHT -> {
                            if (isPlayerActive && !focusInText) {
                                ActiveDesktopPlayerBridge.shortcuts?.onSeekByMs?.invoke(10_000L)
                                true
                            } else {
                                false
                            }
                        }
                        AwtKeyEvent.VK_UP -> {
                            if (isPlayerActive && !focusInText) {
                                ActiveDesktopPlayerBridge.shortcuts?.onAdjustVolume?.invoke(0.05f)
                                true
                            } else {
                                false
                            }
                        }
                        AwtKeyEvent.VK_DOWN -> {
                            if (isPlayerActive && !focusInText) {
                                ActiveDesktopPlayerBridge.shortcuts?.onAdjustVolume?.invoke(-0.05f)
                                true
                            } else {
                                false
                            }
                        }
                        AwtKeyEvent.VK_M -> {
                            if (isPlayerActive && !focusInText) {
                                ActiveDesktopPlayerBridge.shortcuts?.onToggleMute?.invoke()
                                true
                            } else {
                                false
                            }
                        }
                        AwtKeyEvent.VK_F -> {
                            if (isPlayerActive && !focusInText) {
                                toggleFullscreen()
                                true
                            } else {
                                false
                            }
                        }
                        AwtKeyEvent.VK_R -> {
                            if (isPlayerActive && !focusInText) {
                                ActiveDesktopPlayerBridge.shortcuts?.onReconnect?.invoke()
                                true
                            } else {
                                false
                            }
                        }
                        else -> false
                    }
                }
                val kfm = KeyboardFocusManager.getCurrentKeyboardFocusManager()
                kfm.addKeyEventDispatcher(dispatcher)
                onDispose {
                    kfm.removeKeyEventDispatcher(dispatcher)
                }
            }
            CompositionLocalProvider(LocalAppState provides appState) {
                MiTVTheme {
                    when (val current = stack.last()) {
                        is DesktopScreen.Playlists -> PlaylistsScreen(
                            onConnected = {
                                stack.clear()
                                stack.add(DesktopScreen.Home)
                            }
                        )
                        is DesktopScreen.Home -> HomeScreen(
                            onOpenLive = { navigate(DesktopScreen.Catalog(CatalogKind.LIVE)) },
                            onOpenMovies = { navigate(DesktopScreen.Catalog(CatalogKind.MOVIES)) },
                            onOpenSeries = { navigate(DesktopScreen.Catalog(CatalogKind.SERIES)) },
                            onOpenFavorites = { navigate(DesktopScreen.Catalog(CatalogKind.FAVORITES)) },
                            onOpenSearch = { navigate(DesktopScreen.Search) },
                            onOpenPlaylists = { navigate(DesktopScreen.Playlists) }
                        )
                        is DesktopScreen.Catalog -> CatalogScreen(
                            kind = current.kind,
                            onBack = { popBack() },
                            onPlayStream = { url, title, subtitle, type, resumeKey ->
                                navigate(
                                    DesktopScreen.Player(
                                        url = url,
                                        title = title,
                                        subtitle = subtitle,
                                        streamType = type,
                                        resumeKey = resumeKey
                                    )
                                )
                            },
                            onOpenMovie = { navigate(DesktopScreen.MovieDetail(it)) },
                            onOpenSeries = { navigate(DesktopScreen.SeriesDetail(it)) }
                        )
                        is DesktopScreen.MovieDetail -> MovieDetailScreen(
                            movie = current.movie,
                            onBack = { popBack() },
                            onPlay = { url, title, resumeKey ->
                                appState.store.addRecentlyViewed("movie", current.movie.streamId)
                                navigate(
                                    DesktopScreen.Player(
                                        url = url,
                                        title = title,
                                        subtitle = "Película",
                                        streamType = "vod",
                                        resumeKey = resumeKey
                                    )
                                )
                            }
                        )
                        is DesktopScreen.SeriesDetail -> SeriesDetailScreen(
                            series = current.series,
                            onBack = { popBack() },
                            onPlayEpisode = { url, title, subtitle, resumeKey ->
                                appState.store.addRecentlyViewed("series", current.series.seriesId)
                                navigate(
                                    DesktopScreen.Player(
                                        url = url,
                                        title = title,
                                        subtitle = subtitle,
                                        streamType = "series",
                                        resumeKey = resumeKey
                                    )
                                )
                            }
                        )
                        is DesktopScreen.Search -> SearchScreen(
                            onBack = { popBack() },
                            onPlayLive = { ch, url ->
                                appState.store.addRecentlyViewed("live", ch.streamId)
                                navigate(
                                    DesktopScreen.Player(
                                        url = url,
                                        title = ch.name ?: "Canal",
                                        subtitle = "TV en directo",
                                        streamType = "live"
                                    )
                                )
                            },
                            onOpenMovie = {
                                appState.store.addRecentlyViewed("movie", it.streamId)
                                navigate(DesktopScreen.MovieDetail(it))
                            },
                            onOpenSeries = {
                                appState.store.addRecentlyViewed("series", it.seriesId)
                                navigate(DesktopScreen.SeriesDetail(it))
                            }
                        )
                        is DesktopScreen.Player -> DesktopPlayerScreen(
                            url = current.url,
                            title = current.title,
                            subtitle = current.subtitle,
                            streamType = current.streamType,
                            resumeKey = current.resumeKey,
                            isFullscreen = isFullscreen,
                            onToggleFullscreen = { toggleFullscreen() },
                            onClose = {
                                if (isFullscreen) {
                                    setFullscreen(false)
                                }
                                popBack()
                            }
                        )
                    }
                }
            }
        }
    }
}
