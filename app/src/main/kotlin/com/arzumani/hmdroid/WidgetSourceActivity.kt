package com.arzumani.hmdroid

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.*
import androidx.activity.compose.setContent
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Which feed or album a news or photo widget shows. Closing it without a choice keeps the widget as it was. */
class WidgetSourceActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState); enableEdgeToEdge()
        val widget = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0); val result = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widget)
        setResult(RESULT_CANCELED, result)
        val provider = AppWidgetManager.getInstance(this).getAppWidgetInfo(widget)?.provider
        if (provider?.packageName != packageName) { finish(); return }
        val kind = if (provider?.className == NewsWidgetReceiver::class.java.name) WidgetKind.NEWS else WidgetKind.PHOTO
        val store = WidgetStore(this); val model = (application as HmcApplication).session
        setContent {
            SourceList(stringResource(if (kind == WidgetKind.NEWS) R.string.widget_choose_news else R.string.widget_choose_photo), store.source(widget), null, { model.widgetSourcesBlocking(kind) }) { chosen ->
                if (chosen != null) { store.choose(widget, chosen); WidgetWorker.schedule(this); setResult(RESULT_OK, result) }
                finish()
            }
        }
    }
}

/** The home screen picture: off, or another one each day from a chosen source. */
class WallpaperActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState); enableEdgeToEdge()
        val store = WidgetStore(this); val model = (application as HmcApplication).session
        setContent {
            SourceList(stringResource(R.string.wallpaper_title), store.wallpaper, stringResource(R.string.wallpaper_off), { model.widgetSourcesBlocking(null) }) { chosen ->
                store.wallpaper = chosen
                if (chosen == null) WallpaperWorker.cancel(this) else WallpaperWorker.schedule(this)
                finish()
            }
        }
    }
}

@Composable private fun SourceList(title: String, chosen: WidgetSource?, off: String?, read: () -> List<WidgetSource>, choose: (WidgetSource?) -> Unit) {
    val dark = isSystemInDarkTheme(); val text = Color(if (dark) 0xffe8e8e8 else 0xff191919); val muted = Color(if (dark) 0xffbdbdbd else 0xff4d4d4d)
    val offers by produceState<List<WidgetSource>?>(null) { value = withContext(Dispatchers.IO) { runCatching(read).getOrDefault(emptyList()) } }
    fun marked(on: Boolean, label: String) = if (on) "$label ✓" else label
    Column(Modifier.fillMaxSize().background(Color(if (dark) 0xff141414 else 0xfff7f8fa)).safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Label(title, text)
        if (off != null) Action(marked(chosen == null, off), text) { choose(null) }
        when (val rows = offers) {
            null -> Label(stringResource(R.string.working), muted)
            else -> { if (rows.isEmpty()) Label(stringResource(R.string.widget_no_sources), muted)
                rows.forEach { source -> Action(marked(source.app == chosen?.app && source.id == chosen.id, source.title + " · " + source.app), text) { choose(source) } } }
        }
    }
}
