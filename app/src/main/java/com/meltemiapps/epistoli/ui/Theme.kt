package com.meltemiapps.epistoli.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.*

// The look from docs/design (DESIGN_SPEC.md, demo-iphone.html) with the iPhone app's values: a
// full-screen background with an 18% black dim layer, glass surfaces over it, white text, and an
// accent that follows the background.

/** One of the four built-in backgrounds. */
enum class BackgroundPreset(val label: String, val accent: Color, val gradient: LayeredGradient) {
    AEGEAN("Aegean", Color(0xFF1E88E5), LayeredGradient(
        listOf(LayeredGradient.Radial(Color(0xFF5FC3E8), .9f, .6f, .20f, .15f), LayeredGradient.Radial(Color(0xFF0D3B66), .8f, .6f, .85f, .85f)), 165.0, Color(0xFF2A86C4), Color(0xFF0B2D4F))),
    SUNSET("Sunset", Color(0xFFE8590C), LayeredGradient(
        listOf(LayeredGradient.Radial(Color(0xFFFFB36B), .8f, .5f, .70f, .20f), LayeredGradient.Radial(Color(0xFF5B2A86), .9f, .6f, .10f, .90f)), 170.0, Color(0xFFD9603B), Color(0xFF3B1D5C))),
    OLIVE("Olive", Color(0xFF2E7D32), LayeredGradient(
        listOf(LayeredGradient.Radial(Color(0xFFA5C47A), .8f, .5f, .25f, .25f), LayeredGradient.Radial(Color(0xFF243B1C), .9f, .6f, .90f, .85f)), 170.0, Color(0xFF5E7F3A), Color(0xFF1E2F17))),
    NIGHT("Night", Color(0xFF5E5CE6), LayeredGradient(
        listOf(LayeredGradient.Radial(Color(0xFF4B4FA8), .7f, .45f, .75f, .20f), LayeredGradient.Radial(Color(0xFF10162E), .9f, .6f, .15f, .90f)), 170.0, Color(0xFF26285E), Color(0xFF0A0D1F)));

    val key get() = name.lowercase(java.util.Locale.ROOT)
}

/** CSS `radial-gradient(W% H% at X% Y%, color 0%, transparent 70%), …, linear-gradient(Adeg, from, to)`. */
class LayeredGradient(private val radials: List<Radial>, private val angle: Double, private val from: Color, private val to: Color) {
    /** Ellipse radii and centre as fractions of the width and height. Listed top layer first, as in CSS. */
    class Radial(val color: Color, val w: Float, val h: Float, val x: Float, val y: Float)

    fun draw(scope: DrawScope) = with(scope) {
        val a = angle * PI / 180
        val dx = sin(a).toFloat(); val dy = -cos(a).toFloat()
        // CSS makes the gradient line just long enough to reach the corners.
        val half = (abs(size.width * dx) + abs(size.height * dy)) / 2
        drawRect(Brush.linearGradient(listOf(from, to), Offset(center.x - dx * half, center.y - dy * half), Offset(center.x + dx * half, center.y + dy * half)))
        for (r in radials.asReversed()) {
            val cx = r.x * size.width; val cy = r.y * size.height
            val rx = r.w * size.width; val squash = r.h * size.height / rx
            // An ellipse is a circle squashed vertically.
            translate(cx, cy) {
                scale(1f, squash, Offset.Zero) {
                    drawRect(Brush.radialGradient(listOf(r.color, r.color.copy(alpha = 0f)), Offset.Zero, rx * 0.7f),
                        topLeft = Offset(-cx, -cy / squash), size = Size(size.width, size.height / squash))
                }
            }
        }
    }
}

/** WCAG 2 contrast, and the darkest-needed shade of a colour. */
object Contrast {
    fun luminance(c: Color): Double {
        fun linear(v: Float) = if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
        return 0.2126 * linear(c.red) + 0.7152 * linear(c.green) + 0.0722 * linear(c.blue)
    }
    fun ratio(a: Color, b: Color): Double {
        val la = luminance(a); val lb = luminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }
    /** Scaled towards black in small steps until white on it reaches [target]. */
    fun darkened(c: Color, target: Double = 4.6): Color {
        var factor = 1f
        var result = c
        while (ratio(Color.White, result) < target && factor > 0.3f) {
            factor -= 0.01f
            result = Color(c.red * factor, c.green * factor, c.blue * factor)
        }
        return result
    }
}

val Warning = Color(0xFFFFCC00)
val BadgeAmber = Color(0xFFFFB020)
val BadgeGreen = Color(0xFF34C759)
val BadgeText = Color(0xFF1C1C1E)
val ErrorFill = Color(120, 20, 20).copy(alpha = 0.45f)

/** The chosen background (not secret). A chosen photo is copied into the app's own folder. */
class Appearance(private val context: Context) {
    sealed interface Choice {
        data class Preset(val preset: BackgroundPreset) : Choice
        data object Photo : Choice
    }

    var choice by mutableStateOf<Choice>(Choice.Preset(BackgroundPreset.AEGEAN)); private set
    var photo by mutableStateOf<ImageBitmap?>(null); private set
    /** The photo, softened: what glass over it shows. */
    var softPhoto by mutableStateOf<ImageBitmap?>(null); private set
    private var photoAccent by mutableStateOf(BackgroundPreset.AEGEAN.accent)
    private val prefs by lazy { context.getSharedPreferences("appearance", Context.MODE_PRIVATE) }
    private val file get() = File(context.filesDir, "background.jpg")

    val accent: Color get() = when (val c = choice) { is Choice.Preset -> c.preset.accent; Choice.Photo -> photoAccent }
    /** The accent under white text and symbols: the same hue, dark enough for 4.5:1. */
    val accentFill: Color by derivedStateOf { Contrast.darkened(accent) }

    suspend fun load() = withContext(Dispatchers.IO) {
        val saved = prefs.getString(KEY, null)
        if (saved == "photo" && file.exists()) BitmapFactory.decodeFile(file.path)?.let { show(it); return@withContext }
        choice = Choice.Preset(BackgroundPreset.entries.firstOrNull { it.key == saved } ?: BackgroundPreset.AEGEAN)
    }

    suspend fun select(preset: BackgroundPreset) {
        choice = Choice.Preset(preset)
        withContext(Dispatchers.IO) { prefs.edit(commit = true) { putString(KEY, preset.key) } }
    }

    suspend fun usePhoto(data: ByteArray) = withContext(Dispatchers.IO) {
        val bitmap = decodeScaled(data, 2400) ?: throw java.io.IOException("this isn't a picture the app can read")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        show(bitmap)
        prefs.edit(commit = true) { putString(KEY, "photo") }
    }

    private fun show(bitmap: Bitmap) {
        photoAccent = accent(bitmap)
        photo = bitmap.asImageBitmap()
        val w = 48; val h = max(1, 48 * bitmap.height / bitmap.width)
        softPhoto = Bitmap.createScaledBitmap(Bitmap.createScaledBitmap(bitmap, w, h, true), w * 4, h * 4, true).asImageBitmap()
        choice = Choice.Photo
    }

    companion object {
        private const val KEY = "appearance.background"

        /** The photo's average colour, made saturated and dark enough to carry white text. */
        fun accent(bitmap: Bitmap): Color {
            val small = Bitmap.createScaledBitmap(bitmap.copy(Bitmap.Config.ARGB_8888, false), 16, 16, true)
            val px = IntArray(256).also { small.getPixels(it, 0, 16, 0, 0, 16, 16) }
            val r = px.sumOf { it shr 16 and 255 } / 256; val g = px.sumOf { it shr 8 and 255 } / 256; val b = px.sumOf { it and 255 } / 256
            val hsv = FloatArray(3).also { android.graphics.Color.RGBToHSV(r, g, b, it) }
            return Color.hsv(hsv[0].coerceIn(0f, 360f), max(hsv[1], .65f), min(max(hsv[2], .55f), .8f))
        }
    }
}

/** Decodes a picture the right way up, at most [maxSide] pixels on its longest side. Null if it can't be read. */
fun decodeScaled(data: ByteArray, maxSide: Int): Bitmap? = try {
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(data))) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val side = max(info.size.width, info.size.height)
        if (side > maxSide) decoder.setTargetSize(max(1, info.size.width * maxSide / side), max(1, info.size.height * maxSide / side))
    }
} catch (_: java.io.IOException) { null } catch (_: IllegalArgumentException) { null }

val LocalAppearance = staticCompositionLocalOf<Appearance> { error("no appearance") }

/** Where an image that fills [area] (cropping, never stretching) goes. */
private fun fill(image: ImageBitmap, area: Size): Rect {
    val s = max(area.width / image.width, area.height / image.height)
    val w = image.width * s; val h = image.height * s
    return Rect(Offset((area.width - w) / 2, (area.height - h) / 2), Size(w, h))
}

/** Full-screen background: the gradient or photo, then the dim layers. */
@Composable
fun AppBackground(modifier: Modifier = Modifier) {
    val appearance = LocalAppearance.current
    Canvas(modifier.fillMaxSize()) {
        when (val c = appearance.choice) {
            is Appearance.Choice.Preset -> c.preset.gradient.draw(this)
            Appearance.Choice.Photo -> appearance.photo?.let { drawFilled(it, fill(it, size)) }
        }
        drawRect(Color.Black.copy(alpha = 0.18f))
        // The backgrounds are brightest near the top, where titles sit: keeps white text there readable.
        drawRect(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.40f), Color.Transparent), 0f, size.height / 2))
    }
}

private fun DrawScope.drawFilled(image: ImageBitmap, r: Rect) = drawImage(image,
    dstOffset = IntOffset(r.left.roundToInt(), r.top.roundToInt()), dstSize = IntSize(r.width.roundToInt(), r.height.roundToInt()), filterQuality = FilterQuality.Medium)

object Glass {
    /** Cards, lists, the segmented track. */
    const val TINT = 0.30f
    /** Glass buttons inside glass cards need more tint to stand out. */
    const val NESTED = 0.45f
    val border = Color.White.copy(alpha = 0.35f)
    /** Menus, dialogs and the attach sheet. Nearly solid: without live blur, text behind would show through. */
    val sheet = Color(0xFC262632)
}

/**
 * The iPhone's Liquid Glass, drawn with what every supported Android version has: the background's
 * colour shows through a dark film and the accent tint, under a 1 dp white border. Over a photo the
 * glass shows a softened copy of the photo, as real glass would.
 */
fun Modifier.glass(radius: Dp = 26.dp, tint: Float = Glass.TINT): Modifier = composed {
    val appearance = LocalAppearance.current
    val shape = RoundedCornerShape(radius)
    var origin by remember { mutableStateOf(Offset.Zero) }
    val root = LocalRootSize.current
    this
        .onGloballyPositioned { origin = it.positionInRoot() }
        .clip(shape)
        .drawBehind {
            val soft = appearance.softPhoto
            if (appearance.choice == Appearance.Choice.Photo && soft != null && root.width > 0) {
                val r = fill(soft, Size(root.width.toFloat(), root.height.toFloat()))
                drawFilled(soft, r.translate(-origin))
                drawRect(Color.Black.copy(alpha = 0.18f))
            }
            drawRect(Color.Black.copy(alpha = if (tint > Glass.TINT) 0.15f else 0.12f))
            drawRect(appearance.accentFill.copy(alpha = tint))
        }
        .border(1.dp, Glass.border, shape)
}

val LocalRootSize = compositionLocalOf { IntSize.Zero }

@Composable
fun Screen(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) = Box(modifier.fillMaxSize().background(Color.Black)) {
    AppBackground()
    content()
}
