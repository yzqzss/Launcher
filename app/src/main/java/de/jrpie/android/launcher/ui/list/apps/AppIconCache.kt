package de.jrpie.android.launcher.ui.list.apps

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.util.LruCache
import android.util.TypedValue
import de.jrpie.android.launcher.apps.AbstractDetailedAppInfo

/**
 * App icons in the app list, rendered once into bitmaps of the size they are shown in.
 *
 * Most icons are AdaptiveIconDrawables: every new instance (and the list used to create one per
 * bind) renders its layers into a new offscreen bitmap and computes its mask on the first draw.
 * With dozens of icons on screen this made opening and scrolling the list stutter. A bitmap is
 * drawn without any of that. Icons are rendered in the background when the apps are loaded
 * ([prerender]), so the list usually finds them ready.
 *
 * Keyed by the icon drawable of an app info: when the apps are reloaded (install, update, icon
 * pack change) new drawables are used and the old bitmaps are evicted eventually.
 */
object AppIconCache {
    /** Size of the icons in the list layouts (list_apps_row*.xml) */
    private const val ICON_SIZE_SP = 40f

    private val cache = object : LruCache<Drawable, Bitmap>(maxBytes()) {
        override fun sizeOf(key: Drawable, value: Bitmap): Int = value.byteCount
    }

    private var currentSize = 0

    private fun maxBytes(): Int =
        minOf(Runtime.getRuntime().maxMemory() / 6, 64L * 1024 * 1024).toInt()

    fun iconSizePx(context: Context): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_SP, ICON_SIZE_SP, context.resources.displayMetrics
    ).toInt().coerceAtLeast(1)

    @Synchronized
    private fun lookup(icon: Drawable, size: Int): Bitmap? {
        if (size != currentSize) {
            // e.g. the font scale changed
            cache.evictAll()
            currentSize = size
        }
        return cache.get(icon)
    }

    @Synchronized
    private fun store(icon: Drawable, size: Int, bitmap: Bitmap) {
        if (size == currentSize) cache.put(icon, bitmap)
    }

    /** The icon as a bitmap of [size] pixels, rendered now if needed. Main thread. */
    fun get(icon: Drawable, size: Int): Bitmap {
        lookup(icon, size)?.let { return it }
        return render(icon, size, shared = true).also { store(icon, size, it) }
    }

    /**
     * Renders the icons of [apps] that are not cached yet. Called from a background thread;
     * icons that can't be copied for drawing ([Drawable.getConstantState] is null) are left
     * to [get], since drawables must not be drawn on two threads at once.
     */
    fun prerender(context: Context, apps: List<AbstractDetailedAppInfo>) {
        val size = iconSizePx(context)
        for (app in apps) {
            val icon = app.getIcon(context) ?: continue
            if (lookup(icon, size) != null || icon.constantState == null) continue
            try {
                store(icon, size, render(icon, size, shared = false))
            } catch (_: Exception) {
                // e.g. out of memory: rendered on demand instead
            }
        }
    }

    private fun render(icon: Drawable, size: Int, shared: Boolean): Bitmap {
        // draw a copy, so that the bounds of the shared drawable are not changed
        val drawable = icon.constantState?.newDrawable()?.mutate()
            ?: if (shared) icon else throw IllegalStateException("not copyable")
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        // keep the aspect ratio, centered (like ImageView's default fitCenter)
        val w = drawable.intrinsicWidth
        val h = drawable.intrinsicHeight
        if (w > 0 && h > 0 && w != h) {
            val scale = size.toFloat() / maxOf(w, h)
            val dw = (w * scale).toInt()
            val dh = (h * scale).toInt()
            val left = (size - dw) / 2
            val top = (size - dh) / 2
            drawable.setBounds(left, top, left + dw, top + dh)
        } else {
            drawable.setBounds(0, 0, size, size)
        }
        drawable.draw(Canvas(bitmap))
        return bitmap
    }
}
