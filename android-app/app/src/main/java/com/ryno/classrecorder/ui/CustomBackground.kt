package com.ryno.classrecorder.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * The user's custom background image.
 *
 * Picking a picture hands back a one-shot `content://` URI that can be revoked
 * as soon as the picker process goes away, so the image is COPIED into
 * `filesDir/background/` immediately and the app only ever loads its own file.
 *
 * The copy is downscaled and re-encoded once, at pick time, for two reasons:
 * a 12 MP camera photo would be a 48 MB bitmap on the heap every frame, and
 * decoding a fresh large JPEG on each launch is a visible stall behind the
 * splash. 1440px on the long edge is above any phone width this app targets.
 */
object CustomBackground {
    private const val DIR = "background"
    private const val FILE = "custom_background.jpg"
    private const val MAX_EDGE = 1440
    private const val BLUR_MAX_EDGE = 480
    private const val JPEG_QUALITY = 88

    private fun dir(context: Context): File =
        File(context.filesDir, DIR).apply { if (!exists()) mkdirs() }

    private fun file(context: Context): File = File(dir(context), FILE)

    /**
     * Copy [uri] into app storage, replacing any existing background.
     * Returns the stored path, or null when the image could not be decoded.
     */
    @Synchronized
    fun save(context: Context, uri: Uri): String? {
        val parentDir = dir(context)
        var sourceTemp: File? = null
        var decoded: Bitmap? = null
        var oriented: Bitmap? = null
        val out = File(parentDir, FILE)
        val outTmp = File(parentDir, "$FILE.tmp")

        return try {
            sourceTemp = copyUriToTempFile(context, uri, parentDir) ?: return null

            // Decode bounds first so a huge image is never fully allocated.
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(sourceTemp.absolutePath, bounds)
            val scale = PhotoImportPolicy.sampleSize(bounds.outWidth, bounds.outHeight, MAX_EDGE) ?: return null

            decoded = BitmapFactory.decodeFile(
                sourceTemp.absolutePath,
                BitmapFactory.Options().apply { inSampleSize = scale }
            ) ?: return null

            // Honour all 8 EXIF orientations (rotations, flips, transposes).
            oriented = applyExifOrientation(sourceTemp, decoded)
            if (oriented !== decoded) {
                decoded.recycle()
                decoded = null
            }

            val accent = extractPhotoAccent(oriented)
            val compressed = FileOutputStream(outTmp).use { stream ->
                val ok = oriented.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, stream)
                if (ok) {
                    stream.flush()
                    runCatching { stream.fd.sync() }
                }
                ok
            }
            if (!compressed) {
                runCatching { outTmp.delete() }
                return null
            }

            try {
                Files.move(
                    outTmp.toPath(),
                    out.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(
                    outTmp.toPath(),
                    out.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            }
            AppearancePreferences.savePhoto(context, out.absolutePath, accent, match = true)
            out.absolutePath
        } catch (_: Throwable) {
            runCatching { outTmp.delete() }
            null
        } finally {
            if (oriented != null && !oriented.isRecycled) {
                oriented.recycle()
            }
            if (decoded != null && decoded !== oriented && !decoded.isRecycled) {
                decoded.recycle()
            }
            if (sourceTemp != null) {
                runCatching { sourceTemp.delete() }
            }
        }
    }

    /** Tiny bounded sample; extraction never allocates a pixel array at the source image size. */
    private fun extractPhotoAccent(bitmap: Bitmap): Int {
        val samples = IntArray(32 * 32)
        for (y in 0 until 32) for (x in 0 until 32) {
            samples[y * 32 + x] = bitmap.getPixel(
                ((x + 0.5f) * bitmap.width / 32).toInt().coerceAtMost(bitmap.width - 1),
                ((y + 0.5f) * bitmap.height / 32).toInt().coerceAtMost(bitmap.height - 1)
            )
        }
        return PhotoPalette.seed(samples)
    }

    /** Loads an app-owned thumbnail on IO; also upgrades pre-photo-palette backgrounds. */
    @Synchronized
    fun thumbnail(context: Context): ImageBitmap? {
        val path = AppearancePreferences.loadBackgroundPath(context) ?: return null
        if (File(path).length() !in 1..PhotoImportPolicy.MAX_SOURCE_BYTES) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        val sample = PhotoImportPolicy.sampleSize(bounds.outWidth, bounds.outHeight, 240) ?: return null
        val bitmap = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return null
        if (AppearancePreferences.loadPhotoAccentArgb(context) == null) {
            AppearancePreferences.savePhoto(context, path, extractPhotoAccent(bitmap))
        }
        return bitmap.asImageBitmap()
    }

    private fun copyUriToTempFile(context: Context, uri: Uri, parentDir: File): File? {
        val tempFile = File.createTempFile("custom_bg_src_", ".tmp", parentDir)
        var succeeded = false
        return try {
            val input = context.contentResolver.openInputStream(uri) ?: return null
            input.use { src ->
                FileOutputStream(tempFile).use { dst ->
                    if (!PhotoImportPolicy.copyBounded(src, dst)) return null
                    dst.flush()
                }
            }
            if (tempFile.length() <= 0L) {
                null
            } else {
                succeeded = true
                tempFile
            }
        } catch (_: Throwable) {
            null
        } finally {
            if (!succeeded) {
                runCatching { tempFile.delete() }
            }
        }
    }

    private fun applyExifOrientation(sourceFile: File, bitmap: Bitmap): Bitmap {
        val orientation = runCatching {
            ExifInterface(sourceFile.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.setRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.setRotate(-90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(270f)
            else -> return bitmap
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    /**
     * The stored image, already blurred, or null when none is set.
     *
     * The blur is baked in HERE rather than applied per-frame with a RenderEffect.
     * Two reasons: it costs nothing to draw afterwards (a blurred wallpaper is
     * sampled every frame, by the backdrop and again by every glass card), and it
     * survives being composited into the recorded GraphicsLayer that the glass
     * samples — a renderEffect on a sibling layer does not end up inside that
     * layer, which is why the wallpaper still looked sharp.
     */
    fun load(context: Context, blurStrength: Float): ImageBitmap? {
        val path = AppearancePreferences.loadBackgroundPath(context) ?: return null
        val backgroundFile = File(path)
        if (!AppearancePreferences.isInsideBackgroundDir(context, backgroundFile)) return null
        if (!backgroundFile.isFile || !backgroundFile.canRead()) return null
        val fileLength = backgroundFile.length()
        if (fileLength <= 0L || fileLength > PhotoImportPolicy.MAX_SOURCE_BYTES) return null

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { BitmapFactory.decodeFile(backgroundFile.absolutePath, bounds) }
        val scale = PhotoImportPolicy.sampleSize(bounds.outWidth, bounds.outHeight, MAX_EDGE) ?: return null

        val bitmap = runCatching {
            BitmapFactory.decodeFile(
                backgroundFile.absolutePath,
                BitmapFactory.Options().apply { inSampleSize = scale }
            )
        }.getOrNull() ?: return null

        val radius = radiusFor(blurStrength, bitmap.width, bitmap.height)
        val blurred = if (radius > 0) {
            runCatching { blur(bitmap, radius) }.getOrNull() ?: bitmap
        } else {
            bitmap
        }
        if (blurred !== bitmap && !bitmap.isRecycled) {
            bitmap.recycle()
        }
        return blurred.asImageBitmap()
    }

    /**
     * Convert a 0f..1f strength into a pixel radius for THIS image.
     *
     * Scaling by the image's long edge is what makes the slider feel consistent
     * across photos: a 600px image and a 1440px image at the same strength look
     * equally frosted, instead of the small one turning to mush.
     */
    fun radiusFor(strength: Float, width: Int, height: Int): Int {
        if (!strength.isFinite()) return 0
        val s = strength.coerceIn(0f, 1f)
        if (s <= 0.01f) return 0
        val longEdge = maxOf(width, height).coerceAtLeast(1)
        // 0.03 of the long edge at full strength: ~43px on a 1440px image,
        // which is a heavy frost, and nothing at all at zero.
        return (longEdge * 0.03f * s).toInt().coerceAtLeast(1)
    }

    /**
     * Downscales to <= [BLUR_MAX_EDGE]px on the long edge before running an O(n)
     * separable box blur, keeping heap usage bounded and recycling intermediate
     * bitmaps in a finally block.
     */
    private fun blur(source: Bitmap, radius: Int): Bitmap {
        if (radius < 1) return source
        val longEdge = maxOf(source.width, source.height).coerceAtLeast(1)
        val needsDownscale = longEdge > BLUR_MAX_EDGE
        val scaleRatio = if (needsDownscale) BLUR_MAX_EDGE.toFloat() / longEdge.toFloat() else 1f
        val targetW = (source.width * scaleRatio).toInt().coerceAtLeast(1)
        val targetH = (source.height * scaleRatio).toInt().coerceAtLeast(1)
        val scaledRadius = (radius * scaleRatio).toInt().coerceAtLeast(1)

        var working: Bitmap? = null
        var copied: Bitmap? = null
        return try {
            working = if (needsDownscale) {
                Bitmap.createScaledBitmap(source, targetW, targetH, true)
            } else {
                source
            }
            copied = working.copy(Bitmap.Config.ARGB_8888, true) ?: return source
            boxBlurPass(copied, scaledRadius)
        } finally {
            if (copied != null && !copied.isRecycled) {
                copied.recycle()
            }
            if (working != null && working !== source && !working.isRecycled) {
                working.recycle()
            }
        }
    }

    private fun boxBlurPass(input: Bitmap, radius: Int): Bitmap {
        val w = input.width
        val h = input.height
        val pixels = IntArray(w * h)
        input.getPixels(pixels, 0, w, 0, 0, w, h)
        val out = IntArray(w * h)
        val window = radius * 2 + 1

        // Horizontal pass
        val row = IntArray(w)
        for (y in 0 until h) {
            val base = y * w
            var rSum = 0; var gSum = 0; var bSum = 0
            for (i in -radius..radius) {
                val p = pixels[base + i.coerceIn(0, w - 1)]
                rSum += (p shr 16) and 0xFF
                gSum += (p shr 8) and 0xFF
                bSum += p and 0xFF
            }
            for (x in 0 until w) {
                row[x] = ((rSum / window) shl 16) or ((gSum / window) shl 8) or (bSum / window) or -0x1000000
                val add = pixels[base + (x + radius + 1).coerceIn(0, w - 1)]
                val sub = pixels[base + (x - radius).coerceIn(0, w - 1)]
                rSum += ((add shr 16) and 0xFF) - ((sub shr 16) and 0xFF)
                gSum += ((add shr 8) and 0xFF) - ((sub shr 8) and 0xFF)
                bSum += (add and 0xFF) - (sub and 0xFF)
            }
            System.arraycopy(row, 0, out, base, w)
        }

        // Vertical pass
        val col = IntArray(h)
        for (x in 0 until w) {
            var rSum = 0; var gSum = 0; var bSum = 0
            for (i in -radius..radius) {
                val p = out[i.coerceIn(0, h - 1) * w + x]
                rSum += (p shr 16) and 0xFF
                gSum += (p shr 8) and 0xFF
                bSum += p and 0xFF
            }
            for (y in 0 until h) {
                col[y] = ((rSum / window) shl 16) or ((gSum / window) shl 8) or (bSum / window) or -0x1000000
                val add = out[(y + radius + 1).coerceIn(0, h - 1) * w + x]
                val sub = out[(y - radius).coerceIn(0, h - 1) * w + x]
                rSum += ((add shr 16) and 0xFF) - ((sub shr 16) and 0xFF)
                gSum += ((add shr 8) and 0xFF) - ((sub shr 8) and 0xFF)
                bSum += (add and 0xFF) - (sub and 0xFF)
            }
            for (y in 0 until h) {
                pixels[y * w + x] = col[y]
            }
        }

        val result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        result.setPixels(pixels, 0, w, 0, 0, w, h)
        return result
    }

    /** Delete the stored image and clear the preference. */
    @Synchronized
    fun clear(context: Context) {
        runCatching { file(context).delete() }
        AppearancePreferences.saveBackgroundPath(context, null)
    }
}
