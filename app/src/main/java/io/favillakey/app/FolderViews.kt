// FolderViews.kt - the sealed folder's pages. The Android twin of the iPhone
// app's FolderViews. The folder is made or opened by the KEY (one PIN, one
// ENTER); files are sealed on the phone and shown from memory; anything the
// phone can't show is exported as a plain copy, said to be plain.
package io.favillakey.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun sizeText(n: Long): String = when {
    n >= 1_000_000 -> "%.1f MB".format(n / 1_000_000.0)
    n >= 1_000 -> "%.0f KB".format(n / 1_000.0)
    else -> "$n B"
}

@Composable
fun FolderScreen(m: AppModel) {
    val c = Brand.c
    val folder = m.folder
    var viewing by remember { mutableStateOf<FolderStore.Item?>(null) }
    val v = viewing
    if (v != null) { FileView(m, v) { viewing = null }; return }

    // The simpler page (firmware issue #165): the longer words are behind the (i).
    var info by remember { mutableStateOf<BtcInfo?>(null) }
    info?.let { InfoSheet(it) { info = null } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            BackRound("Back to the Vault") { m.closeFolder() }
            Spacer(Modifier.weight(1f))
            if (folder.phase != FolderStore.Phase.OPEN) InfoButton("About the sealed folder") { info = BtcInfo.Folder }
        }
        Text("Sealed folder", style = Simple.title, color = c.ink)
        Spacer(Modifier.height(12.dp))
        when (folder.phase) {
            FolderStore.Phase.ABSENT, FolderStore.Phase.LOCKED -> {
                val absent = folder.phase == FolderStore.Phase.ABSENT
                val shape = RoundedCornerShape(16.dp)
                Row(Modifier.fillMaxWidth().clip(shape).background(c.card).border(1.dp, c.line, shape).padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Box(Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)).background(c.bg), contentAlignment = Alignment.Center) { MenuIcon("lock", c.brass, 24.dp) }
                    Column(Modifier.weight(1f)) {
                        Text(if (absent) "No folder yet" else "Locked", style = Brand.font(17, FontWeight.SemiBold), color = c.ink)
                        Text(if (absent) "Your KEY makes it" else "${folder.sealedCount} file${if (folder.sealedCount == 1) "" else "s"}, ${sizeText(folder.sealedBytes)}", style = Brand.font(14), color = c.grey)
                    }
                }
                Spacer(Modifier.height(12.dp))
                BrandButton(if (m.busy) "ASKING THE KEY" else if (absent) "MAKE THE FOLDER" else "OPEN WITH THE KEY", enabled = !m.busy) { m.folderUnlock() }
                Spacer(Modifier.height(12.dp))
                OnYourKey(io.favillakey.protocol.KeyMenu.Prompt.Folder)
                folder.working.takeIf { it.isNotEmpty() }?.let { Text(it, style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 12.dp)) }
                if (folder.waiting > 0) Text(if (folder.waiting == 1) "1 file is sealed and waiting. It joins the folder at the next open." else "${folder.waiting} files are sealed and waiting. They join the folder at the next open.", style = Brand.small, color = c.brass, modifier = Modifier.padding(top = 12.dp))
                if (m.pendingShares.isNotEmpty()) Text(if (m.pendingShares.size == 1) "1 file is waiting to be sealed. It is added once the folder opens." else "${m.pendingShares.size} files are waiting to be sealed. They are added once the folder opens.", style = Brand.small, color = c.brass, modifier = Modifier.padding(top = 12.dp))
            }
            FolderStore.Phase.OPEN -> FolderOpen(m) { viewing = it }
        }
        m.asking?.let { Spacer(Modifier.height(14.dp)); AskingCard(it) }
        if (folder.note.isNotEmpty()) Text(folder.note, style = Brand.small, color = if (folder.refused) c.danger else c.brass, modifier = Modifier.padding(top = 14.dp))
        Messages(m, Modifier.padding(top = 10.dp))
        Spacer(Modifier.height(32.dp))
    }
}

@Composable
private fun FolderOpen(m: AppModel, onView: (FolderStore.Item) -> Unit) {
    val c = Brand.c
    val folder = m.folder
    Spacer(Modifier.height(14.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.weight(1f)) { BrandButton("ADD FILES", enabled = !m.busy) { m.onPickFolderFiles() } }
    }
    folder.working.takeIf { it.isNotEmpty() }?.let { Text(it, style = Brand.small, color = c.grey, modifier = Modifier.padding(top = 10.dp)) }
    if (folder.items.isEmpty() && folder.working.isEmpty()) {
        Text("No files yet. Add one with the button above, or share a file to Favilla from another app.", style = Brand.body, color = c.grey, modifier = Modifier.padding(top = 18.dp))
    }
    Spacer(Modifier.height(8.dp))
    for (item in folder.items) {
        FileRow(m, item) { onView(item) }
    }
    if (folder.strangers > 0) Text("${folder.strangers} sealed file${if (folder.strangers == 1) "" else "s"} on this phone were sealed with an earlier folder key and are not shown. They are not deleted.", style = Brand.small, color = c.faint, modifier = Modifier.padding(top = 14.dp))
    var sure by remember { mutableStateOf(false) }
    Spacer(Modifier.height(20.dp))
    if (!sure) Text("Delete the whole folder", style = Brand.font(15), color = c.danger, modifier = Modifier.clickable { sure = true })
    else Text("Tap again to delete every sealed file on this phone", style = Brand.font(15, FontWeight.SemiBold), color = c.danger, modifier = Modifier.clickable { sure = false; m.folder.destroy() })
}

@Composable
private fun FileRow(m: AppModel, item: FolderStore.Item, onView: () -> Unit) {
    val c = Brand.c
    var thumb by remember(item.id) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(item.id) { if (item.kind == FolderStore.Kind.IMAGE || item.kind == FolderStore.Kind.PDF) thumb = m.folder.thumb(item) }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable { if (item.kind != FolderStore.Kind.OTHER) onView() else m.shareExport(item) }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        val t = thumb
        if (t != null) Image(t.asImageBitmap(), null, Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.Crop)
        else Box(Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)).background(c.card), contentAlignment = Alignment.Center) {
            Text(item.ext.uppercase().take(4).ifEmpty { "FILE" }, style = Brand.font(11, FontWeight.SemiBold), color = c.grey)
        }
        Column(Modifier.weight(1f)) {
            Text(item.name, style = Brand.font(16), color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(sizeText(item.size) + " · " + SimpleDateFormat("d MMM yyyy", Locale.forLanguageTag("en-AU")).format(Date(item.added * 1000)), style = Brand.small, color = c.grey)
        }
        Text("Export", style = Brand.small, color = c.brass, modifier = Modifier.clickable(enabled = !m.busy) { m.shareExport(item) }.padding(8.dp))
        Text("Delete", style = Brand.small, color = c.danger, modifier = Modifier.clickable { m.folder.delete(listOf(item)) }.padding(8.dp))
    }
}

@Composable
private fun FileView(m: AppModel, item: FolderStore.Item, onBack: () -> Unit) {
    val c = Brand.c
    var bytes by remember(item.id) { mutableStateOf<ByteArray?>(null) }
    var failed by remember(item.id) { mutableStateOf(false) }
    LaunchedEffect(item.id) { val b = m.folder.plain(item); if (b == null) failed = true else bytes = b }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp)) {
        Row(Modifier.padding(vertical = 14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Back", style = Brand.font(15, FontWeight.SemiBold), color = c.brass,
                modifier = Modifier.clip(RoundedCornerShape(50)).border(1.dp, c.line, RoundedCornerShape(50)).clickable { onBack() }.padding(horizontal = 18.dp, vertical = 12.dp))
            Text(item.name, style = Brand.font(16, FontWeight.SemiBold), color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Text("Export", style = Brand.small, color = c.brass, modifier = Modifier.clickable(enabled = !m.busy) { m.shareExport(item) }.padding(8.dp))
        }
        val b = bytes
        when {
            failed -> Text("This file couldn't be opened here. Export it to view it in another app.", style = Brand.body, color = c.danger, modifier = Modifier.padding(top = 20.dp))
            b == null -> Text("Opening…", style = Brand.body, color = c.grey, modifier = Modifier.padding(top = 20.dp))
            item.kind == FolderStore.Kind.IMAGE -> {
                val bmp = remember(b) { BitmapFactory.decodeByteArray(b, 0, b.size) }
                if (bmp != null) Image(bmp.asImageBitmap(), null, Modifier.fillMaxWidth(), contentScale = ContentScale.FillWidth)
                else Text("This image couldn't be shown. Export it instead.", style = Brand.body, color = c.danger)
            }
            item.kind == FolderStore.Kind.TEXT -> Text(String(b, Charsets.UTF_8), style = Brand.font(14), color = c.ink, modifier = Modifier.padding(top = 8.dp))
            item.kind == FolderStore.Kind.PDF -> PdfView(m, b)
            else -> Text("This file is kept sealed. Export it to open it in another app.", style = Brand.body, color = c.grey, modifier = Modifier.padding(top = 20.dp))
        }
        Spacer(Modifier.height(32.dp))
    }
}

@Composable
private fun PdfView(m: AppModel, pdf: ByteArray) {
    val c = Brand.c
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var pages by remember(pdf) { mutableStateOf<List<Bitmap>?>(null) }
    LaunchedEffect(pdf) {
        pages = withContext(Dispatchers.IO) {
            val tmp = File.createTempFile("view", ".pdf", ctx.cacheDir)
            try {
                tmp.writeBytes(pdf)
                ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                    PdfRenderer(pfd).use { r ->
                        (0 until minOf(r.pageCount, 40)).map { i ->
                            r.openPage(i).use { page ->
                                val w = 1200; val h = (page.height * (w.toFloat() / page.width)).toInt()
                                val bmp = Bitmap.createBitmap(w, maxOf(1, h), Bitmap.Config.ARGB_8888)
                                bmp.eraseColor(android.graphics.Color.WHITE)
                                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                bmp
                            }
                        }
                    }
                }
            } catch (e: Exception) { null } finally { tmp.delete() }
        }
    }
    val p = pages
    when {
        p == null -> Text("Rendering…", style = Brand.body, color = c.grey, modifier = Modifier.padding(top = 20.dp))
        p.isEmpty() -> Text("This PDF couldn't be rendered. Export it instead.", style = Brand.body, color = c.danger, modifier = Modifier.padding(top = 20.dp))
        else -> Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            for (page in p) Image(page.asImageBitmap(), null, Modifier.fillMaxWidth().border(1.dp, c.line), contentScale = ContentScale.FillWidth)
        }
    }
}
