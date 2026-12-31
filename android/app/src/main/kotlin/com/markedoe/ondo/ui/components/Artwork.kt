package com.markedoe.ondo.ui.components

import com.markedoe.ondo.core.library.ArtworkAttempts
import com.markedoe.ondo.core.library.ArtworkBreaker
import com.markedoe.ondo.core.library.afterFailure
import com.markedoe.ondo.core.library.CatalogueMatcher
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.BitmapImage
import coil3.Image
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.decode.DataSource
import coil3.network.HttpException
import coil3.request.ImageRequest
import coil3.request.crossfadeMillis
import coil3.request.transformations
import kotlin.math.PI
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.sin

val PosterShape = RoundedCornerShape(10.dp)

/** Pixels a blurred copy of a poster is decoded at: the blur hides any more detail. */
private const val BLURRED_DECODE_SIZE = 96

/**
 * Artwork from the provider, or — when there is none or it fails — a generated cover: a gradient whose hue
 * comes from the title, with the title on it. Lists stay good-looking with incomplete catalogues.
 *
 * A load that fails for the network is asked again a moment later, then [fallbackUrls] are tried in turn (TMDb's still
 * of an episode), before the cover is left for good ([ArtworkAttempts]); its title shows from the first failure. Shown
 * again, the card starts over.
 */
@Composable
fun Artwork(
    url: String?,
    title: String,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    showsTitleFallback: Boolean = true,
    /** At most this many pixels wide and high, rather than the size on screen (blurred copies). */
    decodeSize: Int? = null,
    /** Other addresses of the same picture, tried when [url] does not load. */
    fallbackUrls: List<String> = emptyList(),
) {
    val start = remember(url, fallbackUrls) { ArtworkAttempts.start(url, fallbackUrls) }
    if (start.urls.isEmpty()) {
        GeneratedCover(title, modifier, showsTitleFallback)
        return
    }
    var attempts by remember(start) { mutableStateOf(start) }
    // The next try, waiting a moment after a network error: only composed while one waits (nothing on the way to a
    // picture that loads), and cancelled with the card.
    var pending by remember(start) { mutableStateOf<ArtworkAttempts?>(null) }
    var failed by remember(start) { mutableStateOf(false) }
    pending?.let { next ->
        LaunchedEffect(next) {
            artworkWait(next.waitMs)
            attempts = next
            pending = null
        }
    }
    val context = LocalPlatformContext.current
    val current = attempts.url
    val cover = remember(start) { CoverUnderPicture() }
    val scope = rememberCoroutineScope()
    // The cover is drawn behind the picture: it shows while the picture loads and fades in, and stays if it fails.
    // No subcomposition per item, unlike a loading slot (lists scroll more smoothly). Under an opaque picture that has
    // come, it is not drawn any more: its gradients and hills, unseen, at every frame of every poster of a page.
    Box(modifier.generatedCover(title, shown = { !cover.hidden }), contentAlignment = Alignment.BottomCenter) {
        if (current != null) {
            // A new request for each try ([ArtworkAttempts.attempt]): the same address asked again loads again.
            key(attempts.attempt) {
                val model: Any = remember(current, decodeSize) { if (decodeSize == null) current else ImageRequest.Builder(context).data(current).size(decodeSize).build() }
                AsyncImage(
                    model = model,
                    contentDescription = null,
                    contentScale = contentScale,
                    modifier = Modifier.fillMaxSize().drawBehind { cover.pictureDrawn(scope) },
                    onLoading = { cover.show() },
                    onSuccess = { success ->
                        failed = false
                        artworkBreaker.succeeded(current)
                        if (contentScale == ContentScale.Crop && success.result.image.isOpaque) {
                            cover.pictureCame(fades = success.result.dataSource != DataSource.MEMORY_CACHE)
                        }
                    },
                    onError = { error ->
                        // The title shows from the first failure, as before, while the next tries are made.
                        failed = true
                        cover.show()
                        val throwable = error.result.throwable
                        val next = attempts.afterFailure(throwable, artworkStatus(throwable), artworkBreaker)
                        if (next.waitMs == 0L) attempts = next else pending = next
                    },
                )
            }
        }
        if (failed && showsTitleFallback) CoverTitle(title)
    }
}

/**
 * Whether the generated cover under a picture is still drawn. Read as it is drawn alone: a card composes nothing more
 * for it, only its drawing is recorded again. A picture fades in from the first time it is drawn, not from when it came
 * (a card prepared off screen shows seconds later): the cover stays that long.
 */
@Stable
private class CoverUnderPicture {
    var hidden by mutableStateOf(false)
        private set
    private var came by mutableStateOf(false)
    private var hiding: Job? = null

    fun show() {
        hiding?.cancel()
        hiding = null
        came = false
        hidden = false
    }

    /** The picture has come: it hides the cover once it has faded in ([pictureDrawn]), at once when it does not ([fades]: one from memory). */
    fun pictureCame(fades: Boolean) {
        hiding?.cancel()
        hiding = null
        came = true
        hidden = !fades
    }

    /** The picture is being drawn: the first time since it came, its fade starts. */
    fun pictureDrawn(scope: CoroutineScope) {
        if (!came || hidden || hiding != null) return
        hiding = scope.launch {
            delay(PICTURE_FADE_MS)
            hidden = true
        }
    }
}

/** A picture nothing shows through: a bitmap without transparency (a photo). */
private val Image.isOpaque: Boolean get() = (this as? BitmapImage)?.bitmap?.hasAlpha() == false

/** Called each time a generated cover is drawn, for the tests that count it. */
internal var onCoverDrawn: (() -> Unit)? = null

/** The tries again of every card's pictures, by host ([ArtworkBreaker]); a test gives its own. */
internal var artworkBreaker: ArtworkBreaker = ArtworkBreaker.shared

/** How a card waits before asking again: a coroutine delay; tests replace it to see and release each wait. */
internal var artworkWait: suspend (Long) -> Unit = { delay(it) }

/** The HTTP status the image server answered a failed load with, from Coil's answer (not its message). */
internal fun artworkStatus(error: Throwable?): Int? = (error as? HttpException)?.response?.code

/** A poster as a blurred background (carousel, pages without a backdrop): decoded small, then blurred. */
@Composable
fun BlurredPoster(url: String?, title: String, modifier: Modifier = Modifier) {
    Artwork(url = url, title = title, modifier = modifier.blur(40.dp), showsTitleFallback = false, decodeSize = BLURRED_DECODE_SIZE)
}

/** Longer than the image loader's own fade of a picture that has just come (200 ms). */
private const val PICTURE_FADE_MS = 300L

/**
 * A wide background picture (movie and series pages). While it loads, without one, or when its address leads
 * nowhere, the poster fills the space, blurred, rather than an empty frame. Cropped to fill, it keeps the part of the
 * picture [alignment] says (a TV's header keeps its upper part: the faces).
 */
@Composable
fun Backdrop(url: String?, posterUrl: String?, title: String, modifier: Modifier = Modifier, alignment: Alignment = Alignment.Center, onFailed: (String) -> Unit = {}) {
    // The backdrop has come, and no longer fades in: nothing of the poster shows under it. It goes, rather than being
    // drawn across the whole screen, unseen, at every frame.
    val cover = remember(url) { CoverUnderPicture() }
    val scope = rememberCoroutineScope()
    Box(modifier) {
        if (!cover.hidden) BlurredPoster(url = posterUrl, title = title, modifier = Modifier.fillMaxSize().testTag("backdropPoster"))
        if (!url.isNullOrBlank()) {
            // Over the blurred poster, which stays visible until the backdrop arrives (or for good if it fails: then
            // [onFailed], and TMDb's may take its place).
            AsyncImage(
                model = url,
                contentDescription = null,
                alignment = alignment,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().drawBehind { cover.pictureDrawn(scope) },
                onSuccess = { cover.pictureCame(fades = it.result.dataSource != DataSource.MEMORY_CACHE) },
                onError = { onFailed(url) },
            )
        }
    }
}

/**
 * A poster drawn from the title: a night sky whose hue comes from the title, a moon and two rows of hills,
 * with the title at the bottom (the same idea as the iPhone app's placeholder artwork).
 */
@Composable
fun GeneratedCover(title: String, modifier: Modifier = Modifier, showsTitle: Boolean = true) {
    Box(modifier.generatedCover(title), contentAlignment = Alignment.BottomCenter) {
        if (showsTitle) CoverTitle(title)
    }
}

@Composable
private fun CoverTitle(title: String) {
    Text(
        text = CatalogueMatcher.displayTitle(title).uppercase(),
        color = Color.White,
        fontWeight = FontWeight.Black,
        fontSize = 15.sp,
        lineHeight = 17.sp,
        textAlign = TextAlign.Center,
        maxLines = 3,
        overflow = TextOverflow.Ellipsis,
        style = MaterialTheme.typography.titleMedium.copy(shadow = Shadow(Color.Black.copy(alpha = 0.5f), blurRadius = 8f)),
        modifier = Modifier.padding(horizontal = 10.dp, vertical = 14.dp),
    )
}

/** Draws [GeneratedCover]'s picture behind the content. Its gradients and hills are built once per size, not at every frame, and drawn while [shown]. */
private fun Modifier.generatedCover(title: String, shown: () -> Boolean = { true }): Modifier {
    val seed = title.hashCode()
    val hue = ((seed.toLong() and 0xffff) % 360).toFloat()
    val moonX = 0.3f + ((seed ushr 8) and 0xff) / 255f * 0.4f
    val phase = ((seed ushr 16) and 0xff) / 255f * (2 * PI).toFloat()
    return drawWithCache {
        val sky = Brush.verticalGradient(listOf(Color.hsv(hue, 0.5f, 0.5f), Color.hsv((hue + 25f) % 360f, 0.65f, 0.13f)))
        val moon = Offset(size.width * moonX, size.height * 0.3f)
        val radius = size.minDimension * 0.17f
        val glow = Brush.radialGradient(listOf(Color.White.copy(alpha = 0.32f), Color.Transparent), center = moon, radius = radius * 2.8f)
        val far = hills(size, level = 0.6f, amplitude = 0.05f, waves = 1.6f, phase = phase)
        val near = hills(size, level = 0.72f, amplitude = 0.04f, waves = 2.3f, phase = phase + 1.7f)
        onDrawBehind {
            if (!shown()) return@onDrawBehind
            onCoverDrawn?.invoke()
            drawRect(sky)
            drawCircle(glow, radius = radius * 2.8f, center = moon)
            drawCircle(Color(0xFFF4F1E6).copy(alpha = 0.92f), radius = radius, center = moon)
            drawPath(far, Color.hsv(hue, 0.55f, 0.24f))
            drawPath(near, Color.hsv((hue + 15f) % 360f, 0.6f, 0.12f))
        }
    }
}

private fun hills(size: Size, level: Float, amplitude: Float, waves: Float, phase: Float): Path {
    val path = Path()
    path.moveTo(0f, size.height)
    val steps = 48
    for (step in 0..steps) {
        val x = size.width * step / steps
        val y = size.height * (level + amplitude * sin(phase + waves * 2 * PI * step / steps).toFloat())
        path.lineTo(x, y)
    }
    path.lineTo(size.width, size.height)
    path.close()
    return path
}

/**
 * A channel logo, or its initials when the provider gives none (always fully visible). A dark logo with no ground of its
 * own gets a light one ([LogoGrounds]), as large as the frame the logo is in: [ground] more on each side (the frame's
 * padding), its corners [corner].
 */
@Composable
fun ChannelLogo(url: String?, name: String, ground: Dp, corner: Dp, modifier: Modifier = Modifier) {
    if (url.isNullOrBlank()) {
        Initials(name, modifier.fillMaxSize())
        return
    }
    var loaded by remember(url) { mutableStateOf(false) }
    val plate = remember(url) { LogoPlate() }
    val scope = rememberCoroutineScope()
    val context = LocalPlatformContext.current
    val request = remember(context, url) { ImageRequest.Builder(context).data(url).transformations(LogoGroundCheck(url)).build() }
    // The logo's frame is filled from the start: the initials show there until the logo arrives (or if it fails).
    Box(
        modifier.fillMaxSize().drawBehind {
            if (!loaded || !LogoGrounds.isLight(url)) return@drawBehind
            plate.logoDrawn(scope)
            val spread = ground.toPx()
            drawRoundRect(LightLogoGround, Offset(-spread, -spread), Size(size.width + 2 * spread, size.height + 2 * spread), CornerRadius(corner.toPx()), alpha = plate.alpha)
        },
    ) {
        Initials(name, Modifier.fillMaxSize(), shown = { !loaded })
        AsyncImage(
            model = request,
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize(),
            onLoading = { loaded = false },
            onSuccess = { success ->
                val fades = success.result.dataSource != DataSource.MEMORY_CACHE
                plate.logoCame(if (fades) success.result.request.crossfadeMillis else 0)
                loaded = true
            },
            onError = { loaded = false },
        )
    }
}

/**
 * How much of a dark logo's light ground shows: it comes with the logo, in the same time ([logoCame]), from the first
 * time both are drawn. A logo from memory, which shows at once, has it at once.
 */
@Stable
private class LogoPlate {
    var alpha by mutableFloatStateOf(1f)
        private set
    private var fadeMs = 0
    private var fading: Job? = null

    /** The logo has come, and fades in during [fadeMs] from its first drawing; 0: it does not. */
    fun logoCame(fadeMs: Int) {
        fading?.cancel()
        fading = null
        this.fadeMs = fadeMs
        alpha = if (fadeMs > 0) 0f else 1f
    }

    fun logoDrawn(scope: CoroutineScope) {
        if (fadeMs == 0 || fading != null) return
        fading = scope.launch { animate(0f, 1f, animationSpec = tween(fadeMs, easing = LinearEasing)) { value, _ -> alpha = value } }
    }
}

/** Two letters of the name, half as tall as the space, drawn rather than laid out (one per row of the Live list). */
@Composable
private fun Initials(name: String, modifier: Modifier = Modifier, shown: () -> Boolean = { true }) {
    val letters = remember(name) { name.split(' ', '-', '_', '.').filter { it.isNotBlank() }.take(2).joinToString("") { it.first().uppercase() } }
    val measurer = rememberTextMeasurer()
    val style = LocalTextStyle.current.copy(fontWeight = FontWeight.Black, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(
        modifier.drawWithCache {
            if (size.minDimension <= 0f) return@drawWithCache onDrawBehind {}
            val fontSize = (size.minDimension * 0.5f).toSp()
            val layout = measurer.measure(
                letters,
                style.copy(fontSize = fontSize, lineHeight = fontSize),
                overflow = TextOverflow.Clip,
                maxLines = 1,
                constraints = Constraints(maxWidth = size.width.toInt().coerceAtLeast(0)),
            )
            val topLeft = Offset((size.width - layout.size.width) / 2f, (size.height - layout.size.height) / 2f)
            onDrawBehind { if (shown()) drawText(layout, topLeft = topLeft) }
        },
    )
}

/** 2:3 poster with soft corners and an optional progress bar. */
@Composable
fun Poster(url: String?, title: String, modifier: Modifier = Modifier, progress: Float? = null) {
    Box(
        modifier = modifier
            .aspectRatio(2f / 3f)
            .clip(PosterShape),
    ) {
        Artwork(url = url, title = title, modifier = Modifier.fillMaxSize())
        if (progress != null && progress > 0f) {
            ProgressBar(
                value = progress,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(8.dp),
            )
        }
    }
}

/** Thin rounded progress bar drawn over artwork. */
@Composable
fun ProgressBar(value: Float, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(4.dp)
            .clip(RoundedCornerShape(2.dp))
            .background(Color.White.copy(alpha = 0.3f)),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(value.coerceIn(0f, 1f))
                .height(4.dp)
                .background(MaterialTheme.colorScheme.primary),
        )
    }
}
