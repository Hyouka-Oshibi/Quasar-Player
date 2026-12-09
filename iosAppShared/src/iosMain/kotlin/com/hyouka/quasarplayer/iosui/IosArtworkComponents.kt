package com.hyouka.quasarplayer.iosui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.hyouka.quasarplayer.ui.artwork.ArtworkAspectHelper
import com.hyouka.quasarplayer.ui.settings.ArtworkAspectMode
import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.request.get
import io.ktor.client.statement.readRawBytes
import io.ktor.http.isSuccess
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Bitmap as SkiaBitmap
import org.jetbrains.skia.Canvas as SkiaCanvas
import org.jetbrains.skia.Image as SkiaImage
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Rect as SkiaRect
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Surface as SkiaSurface
import platform.Foundation.NSData
import platform.Foundation.dataWithContentsOfFile
import platform.posix.memcpy

internal object IosSkiaImageCache {
    private const val MAX_ENTRIES = 48
    private val cache = LinkedHashMap<String, ImageBitmap>()
    private val httpClient = HttpClient(Darwin)

    fun get(pathOrUrl: String, maxDimPx: Int, trimLetterbox: Boolean): ImageBitmap? {
        val key = "$maxDimPx|${if (trimLetterbox) "T" else "F"}|$pathOrUrl"
        return cache[key]
    }

    suspend fun load(pathOrUrl: String, maxDimPx: Int, trimLetterbox: Boolean): ImageBitmap? {
        val key = "$maxDimPx|${if (trimLetterbox) "T" else "F"}|$pathOrUrl"
        cache[key]?.let { return it }

        val bmp = withContext(Dispatchers.IO) {
            try {
                val bytes = if (pathOrUrl.startsWith("http://") || pathOrUrl.startsWith("https://")) {
                    val res = httpClient.get(pathOrUrl)
                    if (res.status.isSuccess()) res.readRawBytes() else null
                } else {
                    readFileBytes(pathOrUrl)
                } ?: return@withContext null

                decodeDownscaled(bytes, maxDimPx, trimLetterbox)
            } catch (_: Exception) {
                null
            }
        } ?: return null

        if (cache.size >= MAX_ENTRIES) {
            val firstKey = cache.keys.firstOrNull()
            if (firstKey != null) cache.remove(firstKey)
        }
        cache[key] = bmp
        return bmp
    }

    @OptIn(ExperimentalForeignApi::class)
    private fun readFileBytes(path: String): ByteArray? {
        val nsData = NSData.dataWithContentsOfFile(path) ?: return null
        val len = nsData.length.toInt()
        if (len <= 0) return null
        val out = ByteArray(len)
        out.usePinned { pinned ->
            memcpy(pinned.addressOf(0), nsData.bytes, nsData.length)
        }
        return out
    }

    private fun decodeDownscaled(bytes: ByteArray, maxDimPx: Int, trimLetterbox: Boolean): ImageBitmap? {
        val decoded = SkiaImage.makeFromEncoded(bytes)
        return try {
            val srcW = decoded.width
            val srcH = decoded.height
            if (srcW <= 0 || srcH <= 0) return null

            var cropLeft = 0f
            var cropTop = 0f
            var cropW = srcW.toFloat()
            var cropH = srcH.toFloat()

            if (trimLetterbox && srcW >= 48 && srcH >= 48) {
                val sampleScale = 192f / maxOf(srcW, srcH).toFloat()
                val sampleW = (srcW * sampleScale).toInt().coerceIn(48, srcW)
                val sampleH = (srcH * sampleScale).toInt().coerceIn(48, srcH)
                val sampleBmp = SkiaBitmap()
                try {
                    sampleBmp.allocPixels(ImageInfo.makeN32Premul(sampleW, sampleH))
                    val canvas = SkiaCanvas(sampleBmp)
                    canvas.drawImageRect(
                        image = decoded,
                        src = SkiaRect.makeWH(srcW.toFloat(), srcH.toFloat()),
                        dst = SkiaRect.makeWH(sampleW.toFloat(), sampleH.toFloat()),
                        samplingMode = SamplingMode.LINEAR,
                        paint = null,
                        strict = true
                    )
                    val bounds = ArtworkAspectHelper.detectLetterboxCrop(sampleW, sampleH) { x, y ->
                        sampleBmp.getColor(x, y)
                    }
                    if (!bounds.isFullFrame) {
                        val invX = srcW.toFloat() / sampleW.toFloat()
                        val invY = srcH.toFloat() / sampleH.toFloat()
                        cropLeft = (bounds.left * invX).coerceIn(0f, srcW.toFloat() - 1f)
                        cropTop = (bounds.top * invY).coerceIn(0f, srcH.toFloat() - 1f)
                        cropW = (bounds.width * invX).coerceIn(1f, srcW.toFloat() - cropLeft)
                        cropH = (bounds.height * invY).coerceIn(1f, srcH.toFloat() - cropTop)
                    }
                } finally {
                    sampleBmp.close()
                }
            }

            val needsCrop = cropLeft > 0.5f || cropTop > 0.5f || cropW < srcW - 0.5f || cropH < srcH - 0.5f
            if (!needsCrop && srcW <= maxDimPx && srcH <= maxDimPx) {
                decoded.toComposeImageBitmap()
            } else {
                val scale = (maxDimPx.toFloat() / maxOf(cropW, cropH)).coerceAtMost(1f)
                val dstW = (cropW * scale).toInt().coerceAtLeast(1)
                val dstH = (cropH * scale).toInt().coerceAtLeast(1)
                val surface = SkiaSurface.makeRasterN32Premul(dstW, dstH)
                try {
                    surface.canvas.drawImageRect(
                        image = decoded,
                        src = SkiaRect.makeXYWH(cropLeft, cropTop, cropW, cropH),
                        dst = SkiaRect.makeWH(dstW.toFloat(), dstH.toFloat()),
                        samplingMode = SamplingMode.LINEAR,
                        paint = null,
                        strict = true
                    )
                    val snap = surface.makeImageSnapshot()
                    try {
                        snap.toComposeImageBitmap()
                    } finally {
                        snap.close()
                    }
                } finally {
                    surface.close()
                }
            }
        } finally {
            decoded.close()
        }
    }
}

@Composable
fun IosTrackArt(
    pathOrUrl: String?,
    isForeground: Boolean,
    size: Dp = 48.dp,
    cornerRadius: Dp = 10.dp,
    modifier: Modifier = Modifier
) {
    val maxDim = if (size <= 80.dp) 144 else 512
    var bitmap by remember(pathOrUrl, maxDim) {
        mutableStateOf(pathOrUrl?.let { IosSkiaImageCache.get(it, maxDim, trimLetterbox = false) })
    }
    LaunchedEffect(pathOrUrl, maxDim, isForeground) {
        if (!isForeground) return@LaunchedEffect
        if (!pathOrUrl.isNullOrBlank() && bitmap == null) {
            bitmap = IosSkiaImageCache.load(pathOrUrl, maxDim, trimLetterbox = false)
        }
    }

    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(cornerRadius))
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center
    ) {
        val img = bitmap
        if (img != null) {
            Image(
                bitmap = img,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Icon(
                imageVector = Icons.Default.MusicNote,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                modifier = Modifier.size((size.value * 0.48f).dp.coerceIn(18.dp, 64.dp))
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun IosHeroTrackArt(
    artworkPath: String?,
    aspectMode: ArtworkAspectMode,
    isForeground: Boolean,
    maxWidth: Dp,
    maxHeight: Dp,
    cornerRadius: Dp = 16.dp,
    onLongClick: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val trimLetterbox = aspectMode == ArtworkAspectMode.ADAPTIVE
    var activePath by remember { mutableStateOf(artworkPath) }
    LaunchedEffect(artworkPath, isForeground) {
        if (isForeground) activePath = artworkPath
    }

    var heroBitmap by remember(activePath, trimLetterbox) {
        mutableStateOf(activePath?.let { IosSkiaImageCache.get(it, 640, trimLetterbox = trimLetterbox) })
    }
    LaunchedEffect(activePath, trimLetterbox, isForeground) {
        if (!isForeground) return@LaunchedEffect
        val p = activePath
        if (p.isNullOrBlank()) {
            heroBitmap = null
        } else if (heroBitmap == null) {
            heroBitmap = IosSkiaImageCache.load(p, 640, trimLetterbox = trimLetterbox)
        }
    }

    val targetRatio = remember(heroBitmap, aspectMode, activePath) {
        val bmp = heroBitmap
        if (bmp == null || activePath.isNullOrBlank()) 1f
        else ArtworkAspectHelper.computeDisplayAspectRatio(bmp.width, bmp.height, aspectMode)
    }
    val animatedRatio by animateFloatAsState(
        targetValue = targetRatio,
        animationSpec = tween(durationMillis = 300)
    )

    val (fittedW, fittedH) = ArtworkAspectHelper.fitBoxSize(
        maxWidth = maxWidth.value,
        maxHeight = maxHeight.value,
        aspectRatio = animatedRatio
    )
    val artW = fittedW.dp
    val artH = fittedH.dp

    Box(
        modifier = modifier.size(width = maxWidth, height = maxHeight),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(width = artW, height = artH)
                .clip(RoundedCornerShape(cornerRadius))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .combinedClickable(
                    onClick = {},
                    onLongClick = onLongClick
                ),
            contentAlignment = Alignment.Center
        ) {
            Crossfade(
                targetState = activePath to heroBitmap,
                animationSpec = tween(durationMillis = 280)
            ) { (_, bmp) ->
                if (bmp != null) {
                    Image(
                        bitmap = bmp,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Default.MusicNote,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(80.dp)
                        )
                    }
                }
            }
        }
    }
}
