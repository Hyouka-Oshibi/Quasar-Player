package com.hyouka.quasarplayer.ui.common

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.util.LruCache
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil.compose.SubcomposeAsyncImage
import coil.request.ImageRequest
import com.hyouka.quasarplayer.data.Track
import com.hyouka.quasarplayer.ui.artwork.ArtworkAspectHelper
import com.hyouka.quasarplayer.ui.settings.ArtworkAspectMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private val embeddedArtCache = LruCache<String, ImageBitmap>(100)
private val heroArtCache = LruCache<String, ImageBitmap>(12)

@Composable
fun rememberIsAppForeground(): Boolean {
    val lifecycleOwner = LocalLifecycleOwner.current
    var isForeground by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, _ ->
            isForeground = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        isForeground = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }
    return isForeground
}

private fun decodeSampledBitmap(
    filePath: String?,
    bytes: ByteArray?,
    maxDimPx: Int
): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    if (filePath != null) {
        BitmapFactory.decodeFile(filePath, bounds)
    } else if (bytes != null) {
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    } else {
        return null
    }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

    var sampleSize = 1
    val largest = maxOf(bounds.outWidth, bounds.outHeight)
    while (largest / (sampleSize * 2) >= maxDimPx) {
        sampleSize *= 2
    }

    val opts = BitmapFactory.Options().apply {
        inSampleSize = sampleSize
        inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    return if (filePath != null) {
        BitmapFactory.decodeFile(filePath, opts)
    } else {
        BitmapFactory.decodeByteArray(bytes!!, 0, bytes.size, opts)
    }
}

private suspend fun loadHeroArtworkBitmap(
    context: Context,
    track: Track,
    trimLetterbox: Boolean,
    maxDimPx: Int = 768
): ImageBitmap? {
    val artKey = "${track.id}|${track.artworkPath.orEmpty()}|${if (trimLetterbox) "T" else "F"}"
    heroArtCache.get(artKey)?.let { return it }

    return withContext(Dispatchers.IO) {
        var rawBitmap: Bitmap? = null
        try {
            val artPath = track.artworkPath
            if (!artPath.isNullOrBlank() && File(artPath).exists()) {
                rawBitmap = decodeSampledBitmap(filePath = artPath, bytes = null, maxDimPx = maxDimPx)
            }
            if (rawBitmap == null && !track.uri.isNullOrBlank()) {
                val retriever = MediaMetadataRetriever()
                try {
                    val uri = track.uri.toUri()
                    if (uri.scheme == "content" || uri.scheme == "file") {
                        retriever.setDataSource(context, uri)
                    } else {
                        retriever.setDataSource(track.uri)
                    }
                    val artBytes = retriever.embeddedPicture
                    if (artBytes != null) {
                        rawBitmap = decodeSampledBitmap(filePath = null, bytes = artBytes, maxDimPx = maxDimPx)
                    }
                } finally {
                    try { retriever.release() } catch (_: Exception) {}
                }
            }

            val bmp = rawBitmap ?: return@withContext null
            val finalBitmap = if (trimLetterbox && bmp.width >= 48 && bmp.height >= 48) {
                val crop = ArtworkAspectHelper.detectLetterboxCrop(bmp.width, bmp.height) { x, y ->
                    bmp.getPixel(x, y)
                }
                if (!crop.isFullFrame) {
                    val cropped = Bitmap.createBitmap(bmp, crop.left, crop.top, crop.width, crop.height)
                    if (cropped !== bmp) bmp.recycle()
                    cropped
                } else {
                    bmp
                }
            } else {
                bmp
            }

            val imageBitmap = finalBitmap.asImageBitmap()
            heroArtCache.put(artKey, imageBitmap)
            imageBitmap
        } catch (_: Exception) {
            rawBitmap?.recycle()
            null
        }
    }
}

/**
 * Adaptive Hero Artwork for the Playing Screen (Phone & Tablet).
 * Supports vertical, square, and horizontal thumbnails with optional YouTube
 * letterbox trimming, inside a fixed bounding slot so controls never shift.
 * All decoding, cropping, and aspect animations are strictly gated to foreground.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HeroTrackArt(
    track: Track?,
    aspectMode: ArtworkAspectMode,
    isForeground: Boolean,
    maxWidth: Dp,
    maxHeight: Dp,
    cornerRadius: Dp = 16.dp,
    iconSize: Dp = 96.dp,
    onClick: () -> Unit = {},
    onLongClick: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val trimLetterbox = aspectMode == ArtworkAspectMode.ADAPTIVE

    // Freeze target track while app is backgrounded/screen off so zero decode/crop/animation work runs
    var activeTrack by remember { mutableStateOf(track) }
    LaunchedEffect(track?.id, track?.artworkPath, isForeground) {
        if (isForeground) {
            activeTrack = track
        }
    }

    val cacheKey = remember(activeTrack?.id, activeTrack?.artworkPath, trimLetterbox) {
        activeTrack?.let { "${it.id}|${it.artworkPath.orEmpty()}|${if (trimLetterbox) "T" else "F"}" }
    }

    var heroBitmap by remember(cacheKey) {
        mutableStateOf(cacheKey?.let { heroArtCache.get(it) })
    }

    LaunchedEffect(cacheKey, isForeground) {
        if (!isForeground) return@LaunchedEffect
        val target = activeTrack
        if (target == null) {
            heroBitmap = null
        } else if (heroBitmap == null) {
            heroBitmap = loadHeroArtworkBitmap(context, target, trimLetterbox = trimLetterbox)
        }
    }

    val targetAspectRatio = remember(heroBitmap, aspectMode, activeTrack?.id) {
        val bmp = heroBitmap
        if (bmp == null || activeTrack == null) 1f
        else ArtworkAspectHelper.computeDisplayAspectRatio(bmp.width, bmp.height, aspectMode)
    }
    val animatedAspectRatio by animateFloatAsState(
        targetValue = targetAspectRatio,
        animationSpec = tween(durationMillis = 300),
        label = "heroArtworkAspect"
    )

    val (fittedW, fittedH) = ArtworkAspectHelper.fitBoxSize(
        maxWidth = maxWidth.value,
        maxHeight = maxHeight.value,
        aspectRatio = animatedAspectRatio
    )
    val artW = fittedW.dp
    val artH = fittedH.dp

    // Fixed bounding box keeps surrounding header/title/controls completely stationary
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
                    onClick = onClick,
                    onLongClick = onLongClick
                ),
            contentAlignment = Alignment.Center
        ) {
            Crossfade(
                targetState = cacheKey to heroBitmap,
                animationSpec = tween(durationMillis = 280),
                label = "heroArtworkCrossfade"
            ) { (_, bmp) ->
                if (bmp != null) {
                    Image(
                        bitmap = bmp,
                        contentDescription = activeTrack?.title ?: "Album Art",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.MusicNote,
                            contentDescription = "Default Art",
                            modifier = Modifier.size(iconSize),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun TrackArt(
    track: Track?,
    modifier: Modifier = Modifier,
    iconSize: Dp = 48.dp
) {
    val isForeground = rememberIsAppForeground()
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center
    ) {
        if (track == null) {
            Icon(
                imageVector = Icons.Default.MusicNote,
                contentDescription = "Default Art",
                modifier = Modifier.size(iconSize),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
            return@Box
        }

        val artworkFilePath = track.artworkPath
        if (!artworkFilePath.isNullOrEmpty() && File(artworkFilePath).exists()) {
            SubcomposeAsyncImage(
                model = ImageRequest.Builder(LocalContext.current)
                    .data(File(artworkFilePath))
                    .crossfade(true)
                    .build(),
                contentDescription = track.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
                error = {
                    Icon(
                        imageVector = Icons.Default.MusicNote,
                        contentDescription = "Default Art",
                        modifier = Modifier.size(iconSize),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            )
        } else if (!track.uri.isNullOrEmpty()) {
            val context = LocalContext.current
            val bitmapState = produceState<ImageBitmap?>(
                initialValue = embeddedArtCache.get(track.id),
                key1 = track.id,
                key2 = isForeground
            ) {
                if (value == null && isForeground) {
                    value = withContext(Dispatchers.IO) {
                        try {
                            val retriever = MediaMetadataRetriever()
                            try {
                                val uri = track.uri.toUri()
                                if (uri.scheme == "content" || uri.scheme == "file") {
                                    retriever.setDataSource(context, uri)
                                } else {
                                    retriever.setDataSource(track.uri)
                                }
                                val artBytes = retriever.embeddedPicture
                                artBytes?.let { bytes ->
                                    val bmp = decodeSampledBitmap(filePath = null, bytes = bytes, maxDimPx = 256)
                                        ?.asImageBitmap()
                                    if (bmp != null) embeddedArtCache.put(track.id, bmp)
                                    bmp
                                }
                            } finally {
                                try { retriever.release() } catch (_: Exception) {}
                            }
                        } catch (e: Exception) {
                            null
                        }
                    }
                }
            }

            if (bitmapState.value != null) {
                Image(
                    bitmap = bitmapState.value!!,
                    contentDescription = track.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(
                    imageVector = Icons.Default.MusicNote,
                    contentDescription = "Default Art",
                    modifier = Modifier.size(iconSize),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            Icon(
                imageVector = Icons.Default.MusicNote,
                contentDescription = "Default Art",
                modifier = Modifier.size(iconSize),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
