package com.arzumani.hmdroid

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties

/** HMC's own page addresses, without a slash at the end: with one HMC answers that there is no such page. */
internal enum class HmcSettingsPage(@param:StringRes @get:StringRes val title: Int, val path: String) {
    PEOPLE(R.string.hmc_settings_people, "/_hmc/people"),
    APPS(R.string.hmc_settings_apps, "/_hmc/registry"),
    SETTINGS(R.string.hmc_settings_title, "/_hmc/settings"),
    SYSTEM(R.string.hmc_settings_system, "/_hmc/system")
}

@Composable internal fun HmcSettingsMenu(model: SessionModel, ink: Color, accent: Color, surface: Color) {
    val label = stringResource(R.string.hmc_settings_menu)
    Box {
        Box(Modifier.size(48.dp).clickable(enabled = !model.busy, role = Role.Button) { model.showSettings() }
            .semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
            SharedIcon("settings", accent)
        }
        if (model.screen == Screen.SETTINGS) {
            val offset = with(LocalDensity.current) { IntOffset(0, 48.dp.roundToPx()) }
            Popup(alignment = Alignment.TopEnd, offset = offset, onDismissRequest = model::home,
                properties = PopupProperties(focusable = true)) {
                val shape = RoundedCornerShape(12.dp)
                Column(Modifier.widthIn(min = 180.dp, max = 260.dp).background(surface, shape)
                    .border(1.dp, ink.copy(alpha = .25f), shape).padding(8.dp)) {
                    HmcSettingsPage.entries.forEach { page ->
                        Box(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .clickable(enabled = !model.busy, role = Role.Button) { model.openSettingsPage(page) }
                            .padding(horizontal = 10.dp, vertical = 6.dp), contentAlignment = Alignment.CenterStart) {
                            Label(stringResource(page.title), ink)
                        }
                    }
                }
            }
        }
    }
}
