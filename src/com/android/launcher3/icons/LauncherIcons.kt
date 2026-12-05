/*
 * Copyright (C) 2016 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.android.launcher3.icons

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Path
import android.graphics.Rect
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.InsetDrawable
import android.os.UserHandle
import app.lawnchair.icons.CustomAdaptiveIconDrawable
import app.lawnchair.icons.ExtendedBitmapDrawable.Companion.isFromIconPack
import app.lawnchair.icons.getWrapperBackgroundColor
import app.lawnchair.icons.shouldWrapAdaptive
import com.android.launcher3.Flags
import com.android.launcher3.InvariantDeviceProfile
import com.android.launcher3.dagger.ApplicationContext
import com.android.launcher3.dagger.LauncherAppSingleton
import com.android.launcher3.dagger.LauncherComponentProvider.appComponent
import com.android.launcher3.graphics.ThemeManager
import com.android.launcher3.icons.BaseIconFactory.IconOptions
import com.android.launcher3.pm.UserCache
import com.android.launcher3.util.FlagOp
import com.android.launcher3.util.UserIconInfo
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import java.util.concurrent.ConcurrentLinkedQueue
import javax.inject.Inject

/**
 * Wrapper class to provide access to [BaseIconFactory] and also to provide pool of this class that
 * are threadsafe.
 */
class LauncherIcons
@AssistedInject
internal constructor(
    @ApplicationContext context: Context,
    idp: InvariantDeviceProfile,
    private var themeManager: ThemeManager,
    private var userCache: UserCache,
    @Assisted private val pool: ConcurrentLinkedQueue<LauncherIcons>,
) : BaseIconFactory(context, idp.fillResIconDpi, idp.iconBitmapSize), AutoCloseable {

    init {
        mThemeController = themeManager.themeController
    }

    /** Recycles a LauncherIcons that may be in-use. */
    fun recycle() {
        clear()
        pool.add(this)
    }

    override fun getUserInfo(user: UserHandle): UserIconInfo {
        return userCache.getUserInfo(user)
    }

    /**
     * Lawnchair: never apply profile badges (work / clone / private / instant) to icons.
     * Removing the flags here also clears any badge flags already persisted in the icon
     * cache database, so previously cached icons stop showing badges too.
     */
    override fun getBitmapFlagOp(options: IconOptions?): FlagOp =
        FlagOp.NO_OP.removeFlag(
            BitmapInfo.FLAG_WORK or BitmapInfo.FLAG_INSTANT or
                BitmapInfo.FLAG_CLONE or BitmapInfo.FLAG_PRIVATE
        )

    /**
     * Lawnchair: if a legacy (non-adaptive) icon is a square or a rounded square, fill the
     * configured launcher icon shape with it instead of shrinking it into a shape-shaped
     * background. Icons with any other silhouette keep the default wrapping behavior.
     */
    override fun normalizeAndWrapToAdaptiveIcon(icon: Drawable?, outScale: FloatArray): Drawable? {
        if (icon != null && IconProvider.ATLEAST_OREO && shouldFillIconShape(icon)) {
            outScale[0] = IconNormalizer.ICON_VISIBLE_AREA_FACTOR
            return createFullBleedAdaptiveIcon(icon)
        }
        return super.normalizeAndWrapToAdaptiveIcon(icon, outScale)
    }

    override fun wrapToAdaptiveIcon(icon: Drawable): AdaptiveIconDrawable {
        if (shouldFillIconShape(icon)) {
            return createFullBleedAdaptiveIcon(icon)
        }
        return super.wrapToAdaptiveIcon(icon)
    }

    private fun shouldFillIconShape(icon: Drawable): Boolean {
        if (icon is AdaptiveIconDrawable || icon.isFromIconPack || !shouldWrapAdaptive(mContext)) {
            return false
        }
        return isSquareOrRoundedSquare(icon)
    }

    private fun createFullBleedAdaptiveIcon(icon: Drawable): AdaptiveIconDrawable {
        val background = ColorDrawable(getWrapperBackgroundColor(mContext, icon))
        return CustomAdaptiveIconDrawable(background, createFullBleedForeground(icon))
    }

    /**
     * Adaptive icon layers are laid out at 1.5x of the visible viewport, so scale the drawable
     * back down to fill the masked shape exactly.
     */
    private fun createFullBleedForeground(icon: Drawable): Drawable {
        val width = icon.intrinsicWidth.toFloat()
        val height = icon.intrinsicHeight.toFloat()
        var scaleX = FULL_BLEED_LAYER_SCALE
        var scaleY = FULL_BLEED_LAYER_SCALE
        if (height > width && width > 0) {
            scaleX *= width / height
        } else if (width > height && height > 0) {
            scaleY *= height / width
        }
        val insetX = (1 - scaleX) / 2
        val insetY = (1 - scaleY) / 2
        return InsetDrawable(icon, insetX, insetY, insetX, insetY)
    }

    /** Returns whether the icon is drawn as a square or a rounded square. */
    private fun isSquareOrRoundedSquare(icon: Drawable): Boolean {
        var width = icon.intrinsicWidth
        var height = icon.intrinsicHeight
        if (width <= 0 || height <= 0) {
            width = DETECT_SIZE
            height = DETECT_SIZE
        } else if (width > DETECT_SIZE || height > DETECT_SIZE) {
            val maxSize = maxOf(width, height)
            width = DETECT_SIZE * width / maxSize
            height = DETECT_SIZE * height / maxSize
        }
        width = width.coerceAtLeast(1)
        height = height.coerceAtLeast(1)

        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val oldBounds = Rect(icon.bounds)
        try {
            icon.setBounds(0, 0, width, height)
            icon.draw(Canvas(bitmap))
        } catch (_: Throwable) {
            bitmap.recycle()
            return false
        } finally {
            icon.bounds = oldBounds
        }

        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        bitmap.recycle()

        var minX = width
        var minY = height
        var maxX = -1
        var maxY = -1
        var visiblePixels = 0
        for (y in 0 until height) {
            val rowOffset = y * width
            for (x in 0 until width) {
                if ((pixels[rowOffset + x] ushr 24) > DETECT_ALPHA_THRESHOLD) {
                    visiblePixels++
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }
        if (maxX < 0 || maxY < 0) return false

        val visibleWidth = maxX - minX + 1
        val visibleHeight = maxY - minY + 1
        val aspectRatio = visibleWidth.toFloat() / visibleHeight
        if (aspectRatio < MIN_ASPECT_RATIO || aspectRatio > MAX_ASPECT_RATIO) return false

        val fillRatio = visiblePixels.toFloat() / (visibleWidth * visibleHeight)
        return fillRatio >= MIN_FILL_RATIO
    }

    override fun getShapePath(drawable: AdaptiveIconDrawable, iconBounds: Rect): Path {
        if (!Flags.enableLauncherIconShapes()) return super.getShapePath(drawable, iconBounds)
        return themeManager.iconShape.getPath(iconBounds)
    }

    override fun close() {
        recycle()
    }

    @AssistedFactory
    internal interface LauncherIconsFactory {
        fun create(pool: ConcurrentLinkedQueue<LauncherIcons>): LauncherIcons
    }

    @LauncherAppSingleton
    class IconPool @Inject internal constructor(private val factory: LauncherIconsFactory) {
        private var pool = ConcurrentLinkedQueue<LauncherIcons>()

        fun obtain(): LauncherIcons = pool.let { it.poll() ?: factory.create(it) }

        fun clear() {
            pool = ConcurrentLinkedQueue()
        }
    }

    companion object {

        /**
         * Return a new LauncherIcons instance from the global pool. Allows us to avoid allocating
         * new objects in many cases.
         */
        @JvmStatic
        fun obtain(context: Context): LauncherIcons = context.appComponent.iconPool.obtain()

        @JvmStatic fun clearPool(context: Context) = context.appComponent.iconPool.clear()

        private const val DETECT_SIZE = 48
        private const val DETECT_ALPHA_THRESHOLD = 40
        private const val MIN_ASPECT_RATIO = 0.9f
        private const val MAX_ASPECT_RATIO = 1.1f
        private const val MIN_FILL_RATIO = 0.85f
        private const val FULL_BLEED_LAYER_SCALE = 2f / 3f
    }
}
