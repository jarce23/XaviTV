package com.minuevaapp.tv.player

import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowState
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.win32.StdCallLibrary
import com.sun.jna.win32.W32APIOptions
import java.awt.Rectangle
import javax.swing.SwingUtilities

/**
 * Controlador nativo de pantalla completa sin bordes para Windows Desktop (JNA + User32).
 *
 * Modifica directamente los estilos de la ventana Win32 (`WS_CAPTION`, `WS_THICKFRAME`, etc.)
 * y la posiciona sobre el rectángulo completo del monitor (`rcMonitor`, cubriendo la barra
 * de tareas) SIN llamar a `window.dispose()`, evitando parpadeos, pérdida de contexto Direct3D/Skia
 * o desvinculación de la superficie de vídeo VLCJ.
 */
class DesktopFullscreenController {
    private var activeFullscreen = false
    private var savedBounds: Rectangle? = null
    private var savedPlacement: WindowPlacement = WindowPlacement.Floating
    private var savedStyle: Int = 0
    private var savedExStyle: Int = 0
    private var savedRect: RECT? = null
    private var savedMaximized: Boolean = false
    private var appliedNativeStyle: Boolean = false

    fun setFullscreen(window: ComposeWindow, enable: Boolean, windowState: WindowState): Boolean {
        if (SwingUtilities.isEventDispatchThread()) {
            return applyOnEdt(window, enable, windowState)
        }
        var result = enable
        SwingUtilities.invokeAndWait {
            result = applyOnEdt(window, enable, windowState)
        }
        return result
    }

    private fun applyOnEdt(window: ComposeWindow, enable: Boolean, windowState: WindowState): Boolean {
        if (enable == activeFullscreen) return activeFullscreen
        val isWindows = System.getProperty("os.name").orEmpty().contains("Windows", ignoreCase = true)
        if (isWindows) {
            val handled = if (enable) {
                enterWindowsBorderless(window, windowState)
            } else {
                exitWindowsBorderless(window, windowState)
            }
            if (handled) {
                activeFullscreen = enable
                return activeFullscreen
            }
        }

        // Respaldo multiplataforma si no estamos en Windows o no hay HWND disponible
        if (enable) {
            savedPlacement = windowState.placement
            windowState.placement = WindowPlacement.Fullscreen
        } else {
            windowState.placement = if (savedPlacement == WindowPlacement.Fullscreen) {
                WindowPlacement.Floating
            } else {
                savedPlacement
            }
        }
        activeFullscreen = enable
        return activeFullscreen
    }

    private fun enterWindowsBorderless(window: ComposeWindow, windowState: WindowState): Boolean {
        return runCatching {
            val hwnd = Native.getComponentPointer(window) ?: return@runCatching false
            val user32 = User32Bridge.INSTANCE

            savedPlacement = windowState.placement
            savedBounds = window.bounds
            savedMaximized = user32.IsZoomed(hwnd) != 0

            val rect = RECT()
            if (user32.GetWindowRect(hwnd, rect) == 0) return@runCatching false
            savedRect = rect
            savedStyle = user32.GetWindowLongW(hwnd, GWL_STYLE)
            savedExStyle = user32.GetWindowLongW(hwnd, GWL_EXSTYLE)

            val hMonitor = user32.MonitorFromWindow(hwnd, MONITOR_DEFAULTTONEAREST)
            val monitorInfo = MONITORINFO()
            if (user32.GetMonitorInfoW(hMonitor, monitorInfo) == 0) return@runCatching false

            // Si la ventana estaba maximizada, restaurar antes de retirar bordes para cubrir la barra de tareas
            if (savedMaximized) {
                user32.ShowWindow(hwnd, SW_RESTORE)
            }

            val borderlessStyle = savedStyle and (
                WS_CAPTION or WS_THICKFRAME or WS_MINIMIZEBOX or WS_MAXIMIZEBOX or WS_SYSMENU
                ).inv()
            val borderlessExStyle = savedExStyle and (
                WS_EX_DLGMODALFRAME or WS_EX_CLIENTEDGE or WS_EX_STATICEDGE or WS_EX_WINDOWEDGE
                ).inv()

            user32.SetWindowLongW(hwnd, GWL_STYLE, borderlessStyle)
            user32.SetWindowLongW(hwnd, GWL_EXSTYLE, borderlessExStyle)

            val mr = monitorInfo.rcMonitor
            val width = (mr.right - mr.left).coerceAtLeast(320)
            val height = (mr.bottom - mr.top).coerceAtLeast(240)

            user32.SetWindowPos(
                hwnd,
                HWND_TOP,
                mr.left,
                mr.top,
                width,
                height,
                SWP_FRAMECHANGED or SWP_NOOWNERZORDER or SWP_SHOWWINDOW
            )
            appliedNativeStyle = true
            window.revalidate()
            window.repaint()
            window.toFront()
            window.requestFocus()
            true
        }.getOrDefault(false)
    }

    private fun exitWindowsBorderless(window: ComposeWindow, windowState: WindowState): Boolean {
        if (!appliedNativeStyle) return false
        return runCatching {
            val hwnd = Native.getComponentPointer(window) ?: return@runCatching false
            val user32 = User32Bridge.INSTANCE

            user32.SetWindowLongW(hwnd, GWL_STYLE, savedStyle)
            user32.SetWindowLongW(hwnd, GWL_EXSTYLE, savedExStyle)

            val rect = savedRect
            if (rect != null) {
                val width = (rect.right - rect.left).coerceAtLeast(960)
                val height = (rect.bottom - rect.top).coerceAtLeast(620)
                user32.SetWindowPos(
                    hwnd,
                    HWND_NOTOPMOST,
                    rect.left,
                    rect.top,
                    width,
                    height,
                    SWP_FRAMECHANGED or SWP_NOOWNERZORDER or SWP_SHOWWINDOW
                )
            } else {
                savedBounds?.let { window.bounds = it }
            }

            if (savedMaximized || savedPlacement == WindowPlacement.Maximized) {
                user32.ShowWindow(hwnd, SW_MAXIMIZE)
            }

            appliedNativeStyle = false
            window.revalidate()
            window.repaint()
            true
        }.getOrDefault(false)
    }

    @Structure.FieldOrder("left", "top", "right", "bottom")
    class RECT : Structure() {
        @JvmField var left: Int = 0
        @JvmField var top: Int = 0
        @JvmField var right: Int = 0
        @JvmField var bottom: Int = 0
    }

    @Structure.FieldOrder("cbSize", "rcMonitor", "rcWork", "dwFlags")
    class MONITORINFO : Structure() {
        @JvmField var cbSize: Int = size()
        @JvmField var rcMonitor: RECT = RECT()
        @JvmField var rcWork: RECT = RECT()
        @JvmField var dwFlags: Int = 0
    }

    private interface User32Bridge : StdCallLibrary {
        fun GetWindowLongW(hWnd: Pointer, nIndex: Int): Int
        fun SetWindowLongW(hWnd: Pointer, nIndex: Int, dwNewLong: Int): Int
        fun GetWindowRect(hWnd: Pointer, lpRect: RECT): Int
        fun IsZoomed(hWnd: Pointer): Int
        fun ShowWindow(hWnd: Pointer, nCmdShow: Int): Int
        fun MonitorFromWindow(hWnd: Pointer, dwFlags: Int): Pointer
        fun GetMonitorInfoW(hMonitor: Pointer, lpmi: MONITORINFO): Int
        fun SetWindowPos(
            hWnd: Pointer,
            hWndInsertAfter: Pointer?,
            x: Int,
            y: Int,
            cx: Int,
            cy: Int,
            uFlags: Int
        ): Int

        companion object {
            val INSTANCE: User32Bridge by lazy {
                Native.load("user32", User32Bridge::class.java, W32APIOptions.DEFAULT_OPTIONS)
            }
        }
    }

    private companion object {
        const val GWL_STYLE = -16
        const val GWL_EXSTYLE = -20

        const val WS_CAPTION = 0x00C00000
        const val WS_THICKFRAME = 0x00040000
        const val WS_MINIMIZEBOX = 0x00020000
        const val WS_MAXIMIZEBOX = 0x00010000
        const val WS_SYSMENU = 0x00080000

        const val WS_EX_DLGMODALFRAME = 0x00000001
        const val WS_EX_WINDOWEDGE = 0x00000100
        const val WS_EX_CLIENTEDGE = 0x00000200
        const val WS_EX_STATICEDGE = 0x00020000

        const val SW_MAXIMIZE = 3
        const val SW_RESTORE = 9

        const val MONITOR_DEFAULTTONEAREST = 0x00000002

        val HWND_TOP: Pointer = Pointer.createConstant(0L)
        val HWND_NOTOPMOST: Pointer = Pointer.createConstant(-2L)

        const val SWP_NOOWNERZORDER = 0x0200
        const val SWP_FRAMECHANGED = 0x0020
        const val SWP_SHOWWINDOW = 0x0040
    }
}
