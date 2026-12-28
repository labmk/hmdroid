package com.arzumani.hmdroid

import android.content.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.*
import androidx.core.content.edit
import androidx.glance.*
import androidx.glance.action.clickable
import androidx.glance.appwidget.*
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.color.ColorProvider
import androidx.glance.layout.*
import androidx.glance.semantics.*
import androidx.glance.text.*
import com.arzumani.hmdroid.sdk.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.*

internal enum class WidgetKind(val title: Int, val empty: Int, val role: String) {
    TODAY(R.string.widget_today, R.string.widget_today_empty, "agenda"), TRIP(R.string.widget_trip, R.string.widget_trip_empty, "trip"),
    PHOTO(R.string.widget_photo, R.string.widget_photo_empty, "photo"), NEWS(R.string.widget_news, R.string.widget_news_empty, "news");
    /** The cards of the feed a person can choose between for this widget. */
    fun offers(feed: WidgetFeed) = feed.cards.filter { it.role == role && it.app != null && it.template == if (this == PHOTO) "image" else "list" }
}

internal data class WidgetLine(val text: String, val sub: String?, val app: String?, val uri: String?)
/** Everything one widget draws, worked out before Glance composes it. */
internal class WidgetDrawing(val kind: WidgetKind, val lines: List<WidgetLine> = emptyList(), val headline: String? = null, val note: String? = null,
    val status: Int? = null, val stale: Boolean = false, val picture: android.graphics.Bitmap? = null, val owner: String? = null, val app: String? = null, val uri: String? = null)

internal object HmcWidgets {
    val all = listOf<Pair<HmcWidget, Class<out GlanceAppWidgetReceiver>>>(TodayWidget() to TodayWidgetReceiver::class.java, TripWidget() to TripWidgetReceiver::class.java,
        PhotoWidget() to PhotoWidgetReceiver::class.java, NewsWidget() to NewsWidgetReceiver::class.java)
    /** The picker's pictures, given to the system once per version; it limits how often. */
    suspend fun offerPreviews(context: Context) {
        val settings = context.getSharedPreferences("widget-previews", Context.MODE_PRIVATE); val version = BuildConfig.VERSION_NAME + java.util.Locale.getDefault()
        if (settings.getString("version", null) == version) return
        val manager = GlanceAppWidgetManager(context)
        val receivers = listOf(TodayWidgetReceiver::class, TripWidgetReceiver::class, PhotoWidgetReceiver::class, NewsWidgetReceiver::class)
        if (receivers.all { manager.setWidgetPreviews(it) == GlanceAppWidgetManager.SET_WIDGET_PREVIEWS_RESULT_SUCCESS }) settings.edit { putString("version", version) }
    }
    val round = kotlinx.coroutines.flow.MutableStateFlow(0)
    suspend fun draw(context: Context) { round.value++; all.forEach { (widget, _) -> widget.updateAll(context) } }
    fun placed(context: Context): Map<WidgetKind, List<Int>> = android.appwidget.AppWidgetManager.getInstance(context).let { manager ->
        all.associate { (widget, receiver) -> widget.kind to manager.getAppWidgetIds(ComponentName(context, receiver)).toList() }.filterValues { it.isNotEmpty() }
    }
    fun card(kind: WidgetKind, feed: WidgetFeed, source: WidgetSource?): WidgetCard? = kind.offers(feed).let { cards ->
        if (source != null) cards.firstOrNull { it.app == source.app && it.id == source.id } else cards.firstOrNull { kind == WidgetKind.NEWS && it.id == "headlines" } ?: cards.firstOrNull()
    }
    fun drawing(context: Context, kind: WidgetKind, widget: Int, now: Instant = Instant.now()): WidgetDrawing {
        val store = WidgetStore(context); val reading = store.reading() ?: return WidgetDrawing(kind, status = R.string.widget_sign_in)
        val feed = reading.feed; val source = store.source(widget); val language = java.util.Locale.getDefault().language
        fun line(card: WidgetCard, row: WidgetRow) = WidgetLine(row.text, row.sub, card.app, row.uri ?: card.uri)
        if (kind == WidgetKind.PHOTO) {
            val card = card(kind, feed, source)
            val app = source?.app ?: card?.app
            return WidgetDrawing(kind, picture = store.picture(widget), headline = source?.title ?: card?.title(language), owner = reading.owner, app = app, uri = card?.uri)
        }
        if (kind == WidgetKind.NEWS) {
            val card = card(kind, feed, source) ?: return WidgetDrawing(kind, owner = reading.owner, app = source?.app)
            return WidgetDrawing(kind, card.rows.map { line(card, it) }, status = R.string.widget_private.takeIf { card.masked }, stale = feed.stale(card), owner = reading.owner, app = card.app, uri = card.uri)
        }
        val schedule = WidgetSchedule(feed, reading.readAt, ZoneId.systemDefault())
        if (kind == WidgetKind.TODAY) {
            val used = schedule.agenda + listOfNotNull(schedule.legs); val lines = schedule.today(now)
            return WidgetDrawing(kind, lines.map { line(it.card, it.row) }, note = schedule.nextEventDay(now)?.takeIf { lines.isEmpty() }?.let { context.getString(R.string.widget_next_event, EuropeanFormats.dateValue(it.toString())) },
                stale = used.any(feed::stale), owner = reading.owner, app = (schedule.agenda.firstOrNull() ?: lines.firstOrNull()?.card)?.app)
        }
        val trip = schedule.trip ?: return WidgetDrawing(kind, owner = reading.owner)
        val days = schedule.daysUntilTrip(now) ?: if (trip.starts == null) trip.data.word("value")?.toLongOrNull() else null
        val leg = if (days == null) schedule.nextLeg(now) else null
        return WidgetDrawing(kind, listOfNotNull(leg).map { line(it.card, it.row) }, headline = days?.let { if (it == 0L) context.getString(R.string.widget_leaves_today) else context.resources.getQuantityString(R.plurals.widget_days, it.toInt(), it.toInt()) },
            note = trip.data.word("note"), status = R.string.widget_private.takeIf { trip.masked }, stale = feed.stale(trip), owner = reading.owner, app = trip.app, uri = trip.uri)
    }
    /** What the widget picker shows: invented, so it needs no sign-in and tells nobody anything. */
    fun sample(context: Context, kind: WidgetKind): WidgetDrawing = when (kind) {
        WidgetKind.TODAY -> WidgetDrawing(kind, listOf(R.string.widget_sample_lunch, R.string.widget_sample_piano, R.string.widget_sample_dinner).map { WidgetLine(context.getString(it), null, null, null) })
        WidgetKind.TRIP -> WidgetDrawing(kind, headline = context.resources.getQuantityString(R.plurals.widget_days, 3, 3), note = context.getString(R.string.widget_sample_city))
        WidgetKind.NEWS -> WidgetDrawing(kind, listOf(R.string.widget_sample_library, R.string.widget_sample_trains, R.string.widget_sample_weekend).map { WidgetLine(context.getString(it), null, null, null) })
        WidgetKind.PHOTO -> WidgetDrawing(kind, headline = context.getString(R.string.widget_photo))
    }
}

internal abstract class HmcWidget(val kind: WidgetKind) : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val widget = GlanceAppWidgetManager(context).getAppWidgetId(id)
        val first = withContext(Dispatchers.IO) { HmcWidgets.drawing(context, kind, widget) }
        provideContent {
            // Glance keeps this running for a while and an update then only composes again, so what changed is read here.
            val round by HmcWidgets.round.collectAsState()
            val drawing by produceState(first, round) { value = withContext(Dispatchers.IO) { HmcWidgets.drawing(context, kind, widget) } }
            WidgetFace(drawing)
        }
    }
    override suspend fun providePreview(context: Context, widgetCategory: Int) = HmcWidgets.sample(context, kind).let { provideContent { WidgetFace(it) } }
    override suspend fun onDelete(context: Context, glanceId: GlanceId) { WidgetStore(context).forget(GlanceAppWidgetManager(context).getAppWidgetId(glanceId)) }
}
internal class TodayWidget : HmcWidget(WidgetKind.TODAY)
internal class TripWidget : HmcWidget(WidgetKind.TRIP)
internal class PhotoWidget : HmcWidget(WidgetKind.PHOTO)
internal class NewsWidget : HmcWidget(WidgetKind.NEWS)
abstract class HmcWidgetReceiver : GlanceAppWidgetReceiver() {
    override fun onUpdate(context: Context, appWidgetManager: android.appwidget.AppWidgetManager, appWidgetIds: IntArray) {
        super.onUpdate(context, appWidgetManager, appWidgetIds); WidgetWorker.schedule(context)
    }
}
class TodayWidgetReceiver : HmcWidgetReceiver() { override val glanceAppWidget: GlanceAppWidget = TodayWidget() }
class TripWidgetReceiver : HmcWidgetReceiver() { override val glanceAppWidget: GlanceAppWidget = TripWidget() }
class PhotoWidgetReceiver : HmcWidgetReceiver() { override val glanceAppWidget: GlanceAppWidget = PhotoWidget() }
class NewsWidgetReceiver : HmcWidgetReceiver() { override val glanceAppWidget: GlanceAppWidget = NewsWidget() }

private val paper = ColorProvider(day = Color(0xffffffff), night = Color(0xff1c1c1c))
private val ink = ColorProvider(day = Color(0xff191919), night = Color(0xffe8e8e8))
private val quiet = ColorProvider(day = Color(0xff4d4d4d), night = Color(0xffbdbdbd))

/** A tap names the account it was drawn for: another person signed in meanwhile opens only Home. */
internal fun widgetIntent(context: Context, owner: String?, app: String?, uri: String?): Intent = Intent(context, MainActivity::class.java).setAction("com.arzumani.hmdroid.WIDGET")
    .setData(android.net.Uri.Builder().scheme("hmdroid-widget").authority("open").appendQueryParameter("owner", owner).appendQueryParameter("app", app).appendQueryParameter("uri", uri).build())
    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)

@Composable private fun WidgetFace(drawing: WidgetDrawing) {
    val context = LocalContext.current; val size = LocalSize.current; val name = context.getString(drawing.kind.title)
    fun words(id: Int) = context.getString(id)
    val whole = GlanceModifier.fillMaxSize().appWidgetBackground().cornerRadius(16.dp).background(paper).clickable(actionStartActivity(widgetIntent(context, drawing.owner, drawing.app, drawing.uri)))
    if (drawing.kind == WidgetKind.PHOTO && drawing.picture != null) {
        Box(whole) { Image(ImageProvider(drawing.picture), drawing.headline ?: name, GlanceModifier.fillMaxSize(), ContentScale.Crop) }
        return
    }
    Column(whole.padding(12.dp)) {
        Text(name, maxLines = 1, style = TextStyle(color = quiet, fontSize = 12.sp, fontWeight = FontWeight.Medium))
        Spacer(GlanceModifier.height(4.dp))
        val status = drawing.status
        when {
            status != null -> Text(words(status), maxLines = 2, style = TextStyle(color = ink, fontSize = 16.sp, fontWeight = FontWeight.Medium))
            drawing.lines.isNotEmpty() -> drawing.lines.take(((size.height.value - 40) / 40).toInt().coerceIn(1, 5)).forEach { line ->
                Column(GlanceModifier.fillMaxWidth().padding(vertical = 2.dp).clickable(actionStartActivity(widgetIntent(context, drawing.owner, line.app, line.uri)))) {
                    Text(line.text, maxLines = 1, style = TextStyle(color = ink, fontSize = 14.sp, fontWeight = FontWeight.Medium))
                    line.sub?.let { Text(it, maxLines = 1, style = TextStyle(color = quiet, fontSize = 12.sp)) }
                }
            }
            drawing.headline != null && drawing.kind == WidgetKind.TRIP -> {
                Text(drawing.headline, maxLines = 1, style = TextStyle(color = ink, fontSize = 18.sp, fontWeight = FontWeight.Bold))
                drawing.note?.let { Text(it, maxLines = 1, style = TextStyle(color = quiet, fontSize = 13.sp)) }
            }
            else -> {
                Text(if (drawing.kind == WidgetKind.TRIP && drawing.note != null) drawing.note else words(drawing.kind.empty), maxLines = 2, style = TextStyle(color = ink, fontSize = 16.sp, fontWeight = FontWeight.Medium))
                if (drawing.kind == WidgetKind.TODAY) drawing.note?.let { Text(it, maxLines = 1, style = TextStyle(color = quiet, fontSize = 13.sp)) }
            }
        }
        if (drawing.stale) Text(words(R.string.widget_out_of_date), maxLines = 1, style = TextStyle(color = quiet, fontSize = 11.sp))
    }
}
