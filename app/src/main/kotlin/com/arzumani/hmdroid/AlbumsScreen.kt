package com.arzumani.hmdroid

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.staggeredgrid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp

@Composable internal fun AlbumsScreen(model: NativeViewsModel, palette: NativePalette, modifier: Modifier, room: PaddingValues = PaddingValues(bottom = 16.dp), floating: Boolean = false) {
    val list = model.page.pane == "albums"
    LazyVerticalStaggeredGrid(columns = StaggeredGridCells.Fixed(if (list || model.page.pane == "album-photo") 1 else 2),
        modifier = if (floating) modifier.padding(horizontal = 16.dp) else modifier, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalItemSpacing = 12.dp, contentPadding = PaddingValues(top = room.calculateTopPadding() + if (floating) 12.dp else 0.dp, bottom = room.calculateBottomPadding())) {
        if (list) {
            if (model.albumManifest.isEmpty() && !model.busy) item { Label(stringResource(R.string.native_empty), palette.muted) }
            items(model.albumManifest, key = { it.uri }) { row ->
                Row(Modifier.fillMaxWidth().border(1.dp, palette.border, RoundedCornerShape(8.dp))
                    .background(palette.raised, RoundedCornerShape(8.dp)).clickable(enabled = !model.busy, role = Role.Button) { model.openAlbum(row) }
                    .semantics(mergeDescendants = true) { contentDescription = row.title }.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    row.members.firstOrNull()?.resource?.word("path")?.let { path ->
                        Box(Modifier.width(88.dp)) { NativePicture(model, path, square = true, description = stringResource(R.string.albums_cover)) }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Label(row.title, palette.text)
                        Label(pluralStringResource(R.plurals.albums_count, row.members.size, row.members.size), palette.muted)
                    }
                }
            }
        } else if (model.page.pane == "album-photo") {
            model.page.item?.let { row -> item { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Label(model.itemTitle(row), palette.text)
                model.albumPath(row)?.let { PhotoViewer(model, it) }
            } } }
        } else {
            items(model.page.rows, key = { it.word("id")!! }) { row ->
                Column(Modifier.clickable(enabled = !model.busy, role = Role.Button) { model.openAlbumPhoto(row) }
                    .semantics(mergeDescendants = true) { contentDescription = model.itemTitle(row) }, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    model.albumPath(row)?.let { NativePicture(model, it, square = true, description = model.itemTitle(row)) }
                    Label(model.itemTitle(row), palette.text)
                }
            }
        }
    }
}
