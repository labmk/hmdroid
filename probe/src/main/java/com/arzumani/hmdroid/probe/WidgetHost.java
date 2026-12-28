package com.arzumani.hmdroid.probe;

import android.app.Activity;
import android.appwidget.AppWidgetHost;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProviderInfo;
import android.content.ComponentName;
import android.os.Bundle;
import android.util.Log;
import android.widget.LinearLayout;

/** A home screen for tests: HMdroid's widgets under each other, placed once and kept between starts. */
public final class WidgetHost extends Activity {
    private static final String[] KINDS = {"Today", "Trip", "Photo", "News"};
    private AppWidgetHost host;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        AppWidgetManager manager = AppWidgetManager.getInstance(this);
        host = new AppWidgetHost(this, 1);
        android.content.SharedPreferences placed = getSharedPreferences("widgets", MODE_PRIVATE);
        LinearLayout column = new LinearLayout(this); column.setOrientation(LinearLayout.VERTICAL); column.setPadding(24, 160, 24, 80);
        float scale = getResources().getDisplayMetrics().density;
        for (String kind : KINDS) {
            int id = placed.getInt(kind, 0);
            if (id == 0) {
                id = host.allocateAppWidgetId();
                ComponentName provider = new ComponentName("com.arzumani.hmdroid", "com.arzumani.hmdroid." + kind + "WidgetReceiver");
                Bundle size = new Bundle();
                size.putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 340); size.putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 340);
                size.putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 165); size.putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 165);
                if (!manager.bindAppWidgetIdIfAllowed(id, provider, size)) throw new SecurityException("Widget host is not allowed to bind");
                placed.edit().putInt(kind, id).commit();
            }
            Log.i("HMdroidWidgets", kind + "=" + id);
            AppWidgetProviderInfo info = manager.getAppWidgetInfo(id);
            android.view.View view = host.createView(getApplicationContext(), id, info);
            LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams((int) (340 * scale), (int) (165 * scale)); layout.setMargins(0, 8, 0, 8);
            column.addView(view, layout);
        }
        setContentView(column);
    }
    @Override protected void onStart() { super.onStart(); host.startListening(); }
    @Override protected void onStop() { super.onStop(); host.stopListening(); }
}
