package com.arzumani.hmdroid

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat

internal object ScanShortcuts {
    const val ID = "document-scan"
    private var published: String? = null
    fun intent(context: Context, origin: String, account: String): Intent = Intent(context, ScanActivity::class.java).setAction("com.arzumani.hmdroid.SCAN").putExtra("origin", origin).putExtra("account", account)
    fun clear(context: Context) {
        published = null
        ShortcutManagerCompat.removeDynamicShortcuts(context, listOf(ID))
        ShortcutManagerCompat.disableShortcuts(context, listOf(ID), context.getString(R.string.scan_unavailable))
    }
    fun replace(context: Context, origin: String, account: String, apps: List<LauncherApp>) {
        if (account.isBlank() || apps.none { it.scan != null }) { clear(context); return }
        val signature = origin + "\u0000" + account + apps.toString()
        if (published == signature) return
        val intent = intent(context, origin, account)
        val shortcut = ShortcutInfoCompat.Builder(context, ID).setShortLabel(context.getString(R.string.scan_title))
            .setIcon(IconCompat.createWithResource(context, R.drawable.hmc_mark)).setIntent(intent).build()
        ShortcutManagerCompat.enableShortcuts(context, listOf(shortcut))
        if (ShortcutManagerCompat.setDynamicShortcuts(context, listOf(shortcut))) published = signature
    }
}
