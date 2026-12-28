package com.arzumani.hmdroid

import androidx.core.graphics.toColorInt
import androidx.core.graphics.withScale
import androidx.core.graphics.createBitmap
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import java.nio.ByteBuffer
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import com.caverock.androidsvg.SVG
import kotlinx.serialization.json.*
import java.net.URI
import kotlin.math.*

internal data class NativePalette(val background: Color, val raised: Color, val text: Color, val muted: Color, val accent: Color, val border: Color)
@Composable internal fun nativePalette(model: NativeViewsModel): NativePalette {
    val theme = model.document.document["theme"] as? JsonObject
    val dark = when (theme?.word("scheme")) { "dark" -> true; "light" -> false; else -> isSystemInDarkTheme() }
    val bg = Color(if (dark) 0xff141414 else 0xfff7f8f9)
    var accent = theme?.word("accent")?.let { runCatching { Color(it.toColorInt()) }.getOrNull() } ?: Color(0xffff543a)
    fun contrast(a: Color, b: Color) = (max(a.luminance(), b.luminance()) + .05f) / (min(a.luminance(), b.luminance()) + .05f)
    repeat(20) { if (contrast(accent, bg) < 4.5f) accent = lerp(accent, if (dark) Color.White else Color.Black, .1f) }
    return NativePalette(bg, Color(if (dark) 0xff1c1c1c else 0xffffffff), Color(if (dark) 0xffe8e8e8 else 0xff191919),
        Color(if (dark) 0xffbdbdbd else 0xff4d4d4d), accent, Color(if (dark) 0xff444444 else 0xffcccccc))
}

@Composable internal fun SharedIcon(name: String, color: Color, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val icons = remember { Json.parseToJsonElement(context.assets.open("hm-icons.json").bufferedReader().use { it.readText() }).jsonObject["icons"]!!.jsonObject }
    val hex = "#%06x".format(color.toArgb() and 0xffffff)
    val picture = remember(name, hex) {
        val body = icons.word(name) ?: icons.word("info")!!
        SVG.getFromString("<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 24 24\" fill=\"$hex\" color=\"$hex\">$body</svg>").renderToPicture(24, 24)
    }
    Canvas(modifier.size(24.dp)) { drawContext.canvas.nativeCanvas.let { c -> c.withScale(size.width / 24f, size.height / 24f) { drawPicture(picture) } } }
}

@Composable internal fun NativePicture(model: NativeViewsModel, path: String, square: Boolean, modifier: Modifier = Modifier, detail: Boolean = false, description: String? = null, edge: Int = if (detail) 2048 else 768, corner: androidx.compose.ui.unit.Dp = 8.dp) {
    val palette = nativePalette(model)
    val albumResource = model.isAlbumPane
    val request = PictureLoader.Key((if (albumResource) "album:" else "") + model.carriedGeneration, path, edge)
    // Keyed state: a reused tile starts empty instead of showing the picture it held before.
    var finished by remember(model, request) { mutableStateOf(false) }
    var bitmap by remember(model, request) { mutableStateOf(model.pictures.held(request)) }
    LaunchedEffect(model, request) {
        if (bitmap == null) { bitmap = try { model.pictures.get(request) } catch (stopped: kotlinx.coroutines.CancellationException) { throw stopped } catch (_: Exception) { null }; finished = true }
    }
    val frame = modifier.fillMaxWidth().clip(RoundedCornerShape(corner)).background(palette.raised)
    bitmap?.let { image ->
        Image(image.asImageBitmap(), description ?: if (detail) stringResource(R.string.carried_preview) else null, frame.aspectRatio(if (square) 1f else (image.width.toFloat() / image.height)), contentScale = if (square) ContentScale.Crop else ContentScale.Fit)
    } ?: Box(frame.heightIn(min = 80.dp).padding(12.dp)) { Label(stringResource(if (finished) R.string.native_media_unavailable else R.string.working), palette.muted) }
}

internal fun decodeNativePicture(data: ByteArray, edge: Int): Bitmap {
    val svg = data.take(512).toByteArray().toString(Charsets.UTF_8).let { "<svg" in it }
    return if (svg) {
        require(data.size <= 256 * 1024)
        val text = data.toString(Charsets.UTF_8)
        require(!text.contains("<!DOCTYPE", true) && !text.contains("<!ENTITY", true))
        val document = SVG.getFromString(text)
        val box = document.documentViewBox
        val ratio = if (box != null && box.width() > 0 && box.height() > 0) box.width() / box.height() else 1f
        val width = min(edge, 768); val height = (width / ratio).roundToInt().coerceIn(1, 2048)
        createBitmap(width, height, Bitmap.Config.ARGB_8888).also { document.renderToCanvas(android.graphics.Canvas(it)) }
    } else {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(data))) { decoder, info, _ ->
                val factor = min(1f, edge.toFloat() / max(info.size.width, info.size.height))
            decoder.setTargetSize(max(1, (info.size.width * factor).roundToInt()), max(1, (info.size.height * factor).roundToInt()))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    }
}

internal fun mapPoint(lon: Double, lat: Double): Offset {
    val y = .5 - ln(tan(Math.PI / 4 + Math.toRadians(lat.coerceIn(-85.051, 85.051)) / 2)) / (2 * Math.PI)
    return Offset((lon / 360 + .5).toFloat(), y.toFloat())
}
/** The coastlines, in the map's own units. */
@Composable internal fun rememberLand(): Path { val context = LocalContext.current; return remember {
        val value = Json.parseToJsonElement(context.assets.open("ne-land.json").bufferedReader().use { it.readText() }).jsonObject
        Path().apply {
            fillType = PathFillType.EvenOdd
            value.objects("features").forEach { feature ->
                val geometry = feature["geometry"]!!.jsonObject
                val coordinates = geometry["coordinates"]!!.jsonArray
                val polygons = if (geometry.word("type") == "Polygon") listOf(coordinates) else coordinates.map { it.jsonArray }
                polygons.forEach { polygon -> polygon.forEach { ring ->
                    ring.jsonArray.forEachIndexed { index, p ->
                        val point = mapPoint(p.jsonArray[0].jsonPrimitive.double, p.jsonArray[1].jsonPrimitive.double)
                        if (index == 0) moveTo(point.x, point.y) else lineTo(point.x, point.y)
                    }; close()
                } }
            }
        }
    } }
@Composable internal fun NativeMap(model: NativeViewsModel, open: (JsonObject) -> Unit = model::detail) {
    val palette = nativePalette(model)
    val geo = model.field("geo").orEmpty()
    val points = model.page.rows.mapNotNull { item -> (item[geo] as? JsonObject)?.let { value ->
        item to mapPoint(value["lon"]!!.jsonPrimitive.double, value["lat"]!!.jsonPrimitive.double)
    } }
    val land = rememberLand()
    var zoom by remember(model.page.kind) { mutableFloatStateOf(1f) }
    val centre = remember(points.map { it.first.word("id") }) {
        if (points.isEmpty()) Offset(.5f, .5f) else Offset(points.map { it.second.x }.average().toFloat(), points.map { it.second.y }.average().toFloat())
    }
    var center by remember(centre) { mutableStateOf(centre) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        NativeButton(stringResource(R.string.native_zoom_in), "add", palette, action = { zoom = (zoom * 1.5f).coerceAtMost(64f) })
        NativeButton(stringResource(R.string.native_zoom_out), "map", palette, action = { zoom = (zoom / 1.5f).coerceAtLeast(.4f) })
    }
    val description = stringResource(R.string.native_map_overview)
    Canvas(Modifier.fillMaxWidth().height(280.dp).clip(RoundedCornerShape(8.dp)).background(palette.background).semantics { contentDescription = description }
        .pointerInput(centre) { detectTransformGestures { centroid, pan, factor, _ ->
            val old = size.width * 2.5f * zoom
            zoom = (zoom * factor).coerceIn(.4f, 64f)
            val next = size.width * 2.5f * zoom
            val local = centroid - Offset(size.width / 2f, size.height / 2f)
            center += local / old - (local + pan) / next
            center = Offset(((center.x % 1f) + 1f) % 1f, center.y.coerceIn(0f, 1f))
        } }
        .pointerInput(points, center, zoom, open) { detectTapGestures { location ->
            val scale = size.width * 2.5f * zoom
            points.minByOrNull { (_, p) ->
                val dx = p.x - center.x; val wrapped = dx - round(dx)
                (Offset(size.width / 2f + wrapped * scale, size.height / 2f + (p.y - center.y) * scale) - location).getDistance()
            }?.let { (item, point) ->
                val dx = point.x - center.x; val p = Offset(size.width / 2f + (dx - round(dx)) * scale, size.height / 2f + (point.y - center.y) * scale)
                if ((p - location).getDistance() <= 28.dp.toPx()) open(item)
            }
        } }) {
        val scale = size.width * 2.5f * zoom
        for (world in -1..1) withTransform({ translate(size.width / 2 - (center.x - world) * scale, size.height / 2 - center.y * scale); scale(scale, scale, Offset.Zero) }) {
            drawPath(land, palette.border)
        }
        points.forEach { (_, p) ->
            val dx = p.x - center.x
            val position = Offset(size.width / 2 + (dx - round(dx)) * scale, size.height / 2 + (p.y - center.y) * scale)
            drawCircle(palette.raised, 9.dp.toPx(), position); drawCircle(palette.accent, 6.dp.toPx(), position)
        }
    }
    Label(stringResource(R.string.native_map_credit), palette.muted)
}
