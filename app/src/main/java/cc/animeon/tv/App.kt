package cc.animeon.tv

import android.app.Application
import cc.animeon.tv.data.Net
import cc.animeon.tv.data.Prefs
import cc.animeon.tv.data.Session
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class App : Application(), ImageLoaderFactory {
    companion object {
        /** content providers are queried on binder threads, possibly before onCreate() finished */
        val ready = java.util.concurrent.CountDownLatch(1)
    }

    override fun onCreate() {
        super.onCreate()
        Perf.init(this)
        CrashLog.install(this)
        Prefs.init(this)
        Net.init(this)
        Session.load()
        WatchNext.init(this)
        ready.countDown()
    }

    override fun newImageLoader(): ImageLoader {
        val http = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                chain.proceed(chain.request().newBuilder().header("User-Agent", Net.UA).build())
            }
            .build()
        return ImageLoader.Builder(this)
            .okHttpClient(http)
            .memoryCache { MemoryCache.Builder(this).maxSizePercent(0.2).build() }
            .diskCache { DiskCache.Builder().directory(cacheDir.resolve("img")).maxSizeBytes(300L * 1024 * 1024).build() }
            .respectCacheHeaders(false)
            .crossfade(if (Perf.lite) 0 else 220)
            .allowRgb565(Perf.lite)
            .components { add(coil.decode.SvgDecoder.Factory()) }
            .build()
    }
}
