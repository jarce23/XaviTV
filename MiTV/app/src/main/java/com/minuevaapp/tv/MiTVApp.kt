package com.minuevaapp.tv

import android.app.Application
import android.content.ComponentCallbacks2
import android.graphics.Bitmap
import coil.Coil
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import coil.size.Precision
import com.minuevaapp.tv.data.PlaylistStore
import com.minuevaapp.tv.data.XtreamRepository
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class MiTVApp : Application(), ImageLoaderFactory {
    lateinit var store: PlaylistStore
        private set

    lateinit var okHttpClient: OkHttpClient
        private set

    lateinit var coilHttpClient: OkHttpClient
        private set

    @Volatile
    var repo: XtreamRepository? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        val sharedPool = ConnectionPool(8, 5, TimeUnit.MINUTES)
        okHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .followRedirects(true)
            .followSslRedirects(true)
            .connectionPool(sharedPool)
            .build()

        // Cliente aislado para carátulas/logos: evita que URLs de imágenes muertas saturen las llamadas de la API Xtream
        coilHttpClient = okHttpClient.newBuilder()
            .dispatcher(
                Dispatcher().apply {
                    maxRequests = 16
                    maxRequestsPerHost = 6
                }
            )
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .writeTimeout(8, TimeUnit.SECONDS)
            .build()

        store = PlaylistStore(this)
        store.active().let { repo = XtreamRepository(it, okHttpClient) }
    }

    override fun newImageLoader(): ImageLoader {
        // Detectar límite de RAM del dispositivo (Fire TV Stick suele tener 1 GB - 1,5 GB de RAM)
        val maxHeapBytes = Runtime.getRuntime().maxMemory()
        val isLowRam = BuildConfig.FORCE_SOFTWARE_DECODER || maxHeapBytes <= 256L * 1024 * 1024
        val maxCapBytes = if (isLowRam) 12L * 1024 * 1024 else 20L * 1024 * 1024
        val strictMaxCacheBytes = (maxHeapBytes / 10).coerceAtMost(maxCapBytes).toInt()

        return ImageLoader.Builder(this)
            .okHttpClient(coilHttpClient)
            .precision(Precision.INEXACT)
            .bitmapConfig(Bitmap.Config.RGB_565)
            .allowRgb565(true)
            .allowHardware(!BuildConfig.FORCE_SOFTWARE_DECODER)
            .crossfade(if (BuildConfig.FORCE_SOFTWARE_DECODER) 0 else 120)
            .respectCacheHeaders(false)
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizeBytes(strictMaxCacheBytes)
                    .strongReferencesEnabled(true)
                    .weakReferencesEnabled(false)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("image_cache"))
                    .maxSizeBytes(32L * 1024 * 1024) // 32 MB
                    .build()
            }
            .build()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
        ) {
            runCatching { Coil.imageLoader(this).memoryCache?.clear() }
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        runCatching { Coil.imageLoader(this).memoryCache?.clear() }
    }

    companion object {
        lateinit var instance: MiTVApp
            private set
    }
}
