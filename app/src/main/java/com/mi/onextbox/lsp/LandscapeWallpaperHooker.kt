package com.mi.onextbox.lsp

import android.app.WallpaperManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.RectF
import android.os.ParcelFileDescriptor
import android.service.wallpaper.WallpaperService
import android.view.WindowManager
import com.mi.onextbox.lsp.LspConfig.LauncherFeature
import com.mi.onextbox.lsp.compat.ModernHookRegistry
import java.nio.ByteBuffer
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.Executor

/**
 * 가로 화면 배경: 확대해서 채우는 대신 사진 전체를 가운데에 두고 양옆은 같은 사진을 흐리게 깔아 줌.
 *
 * SystemUI 는 세로 화면 높이에 맞춘 그림판 한 장에 배경을 그리고, 가로에서는 그 가운데 띠만 크게 보임.
 * 그래서 화면이 가로일 때만 그 띠에 맞춰 그린 그림을 순정 그리기에 넘기고, 방향이 바뀌면 다시 그리게 함.
 */
internal object LandscapeWallpaperHooker {
    private const val TAG = "ONextBox-Wallpaper"
    private const val SERVICE = "com.android.systemui.wallpapers.ImageWallpaper"
    private val drawn = Collections.synchronizedMap(WeakHashMap<Any, Boolean>())
    private var last = ""

    fun hook(loader: ClassLoader) {
        runCatching {
            if (!LspConfig.isLauncherFeatureEnabledXposed(LauncherFeature.HomeRotation)) {
                HookLog.i(TAG, "Landscape wallpaper skipped: home rotation is off")
                return
            }
            val service = loader.loadClass(SERVICE)
            val engine = loader.loadClass("$SERVICE\$CanvasEngine")
            val outer = engine.declaredFields.single { it.type == service }.apply { isAccessible = true }
            val executor = service.getDeclaredField("mLongExecutor").apply { isAccessible = true }
            val redraw = engine.getDeclaredMethod("drawFrameInternal").apply { isAccessible = true }
            val draw = engine.getDeclaredMethod("drawFrameOnCanvas", Bitmap::class.java).apply { isAccessible = true }
            val changed = engine.getDeclaredMethod("onDisplayChanged", Int::class.javaPrimitiveType)
                .apply { isAccessible = true }

            ModernHookRegistry.installFast("$TAG:draw", draw) { chain ->
                val wallpaper = chain.thisObject as WallpaperService.Engine
                val composed = runCatching { compose(wallpaper, chain.getArg(0) as Bitmap?) }
                    .onFailure { HookLog.w(TAG, "Landscape wallpaper not composed", it) }.getOrNull()
                if (composed == null) chain.proceed() else chain.proceed(arrayOf<Any>(composed))
            }
            ModernHookRegistry.installFast("$TAG:rotate", changed) { chain ->
                val result = chain.proceed()
                runCatching {
                    val wallpaper = chain.thisObject as WallpaperService.Engine
                    val landscape = screen(wallpaper)?.let { it.first > it.second } ?: return@runCatching
                    if ((drawn[wallpaper] ?: false) == landscape) return@runCatching
                    drawn[wallpaper] = landscape
                    (executor.get(outer.get(wallpaper)) as Executor).execute {
                        runCatching { redraw.invoke(wallpaper) }
                            .onFailure { HookLog.w(TAG, "Wallpaper redraw failed", it) }
                    }
                }.onFailure { HookLog.w(TAG, "Wallpaper rotation not handled", it) }
                result
            }
            HookLog.i(TAG, "Landscape wallpaper hook installed")
        }.onFailure { HookLog.w(TAG, "Landscape wallpaper unavailable", it) }
    }

    private fun screen(engine: WallpaperService.Engine): Pair<Int, Int>? {
        val bounds = engine.displayContext?.getSystemService(WindowManager::class.java)
            ?.maximumWindowMetrics?.bounds ?: return null
        return bounds.width() to bounds.height()
    }

    /** 가로가 아니거나 사진이 이미 가로로 길면 null (순정 그대로). */
    private fun compose(engine: WallpaperService.Engine, stock: Bitmap?): Bitmap? {
        val (screenWidth, screenHeight) = screen(engine) ?: return null
        val landscape = screenWidth > screenHeight
        drawn[engine] = landscape
        if (!landscape || stock == null || stock.isRecycled) return null
        val frame = engine.surfaceHolder?.surfaceFrame ?: return null
        val width = frame.width()
        val height = frame.height()
        if (width <= 0 || height <= 0) return null

        // 잘라내기 전 원본이 남아 있으면 그것을, 없으면 시스템이 잘라 둔 그림을 씀.
        val original = runCatching { original(engine) }
            .onFailure { HookLog.w(TAG, "Original wallpaper unreadable", it) }.getOrNull()
        val image = original ?: stock
        val state = "surface=${width}x$height, screen=${screenWidth}x$screenHeight, " +
            "stock=${stock.width}x${stock.height}, original=${original?.let { "${it.width}x${it.height}" }}"
        if (state != last) {
            last = state
            HookLog.i(TAG, "Wallpaper draw: $state")
        }
        if (image.width.toLong() * screenHeight * 10 >= image.height.toLong() * screenWidth * 8) return null

        // 가로 화면에 실제로 보이는 띠(그림판 좌표).
        val zoom = maxOf(screenWidth.toFloat() / width, screenHeight.toFloat() / height)
        val bandWidth = screenWidth / zoom
        val bandHeight = screenHeight / zoom
        fun centred(w: Float, h: Float) = RectF((width - w) / 2, (height - h) / 2, (width + w) / 2, (height + h) / 2)

        // 아주 작게 줄였다가 늘려서 흐림 효과를 냄.
        val tiny = Bitmap.createScaledBitmap(image, 24, (24L * image.height / image.width).toInt().coerceAtLeast(1), true)
        val soft = Bitmap.createScaledBitmap(tiny, 192, (192L * image.height / image.width).toInt().coerceAtLeast(1), true)
        val cover = maxOf(bandWidth / soft.width, bandHeight / soft.height)
        val fit = minOf(bandWidth / image.width, bandHeight / image.height)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        canvas.drawBitmap(soft, null, centred(soft.width * cover, soft.height * cover), paint)
        canvas.drawBitmap(image, null, centred(image.width * fit, image.height * fit), paint)
        return result
    }

    private fun original(engine: WallpaperService.Engine): Bitmap? {
        val context = engine.displayContext ?: return null
        val which = if (engine.wallpaperFlags and 3 == WallpaperManager.FLAG_LOCK) {
            WallpaperManager.FLAG_LOCK
        } else {
            WallpaperManager.FLAG_SYSTEM
        }
        val manager = WallpaperManager.getInstance(context)
        // getCropped=false 는 숨겨진 기능이라 이름과 모양으로 찾음 (SystemUI 안에서만 읽을 수 있음).
        val method = manager.javaClass.methods.single {
            it.name == "getWallpaperFile" && it.parameterTypes.contentEquals(
                arrayOf<Class<*>?>(Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType),
            )
        }
        val file = method.invoke(manager, which, false) as ParcelFileDescriptor?
            ?: return null
        val bytes = ParcelFileDescriptor.AutoCloseInputStream(file).use { it.readBytes() }
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val longest = maxOf(info.size.width, info.size.height)
            if (longest > 2048) {
                decoder.setTargetSize(info.size.width * 2048 / longest, info.size.height * 2048 / longest)
            }
        }
    }
}
