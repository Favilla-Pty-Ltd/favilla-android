// FolderStore.kt - the sealed folder's files on this phone (firmware issue
// #111). The Android twin of the iPhone app's FolderStore. Everything on disk
// is sealed (protocol SealedFolder, same vectors): the folder key is here only
// while the folder is open, and only in memory. Opening asks the KEY
// (AppModel.folderUnlock); locking drops the key, the list and any plain copy.
//
// On disk, under filesDir/SealedFolder:
//   folder.key   the wrapped folder key and its challenge (hex lines)
//   files/<id>   one sealed file each; the name is inside, sealed
//   thumbs/<id>  a small sealed picture of an image or a PDF's first page
//
// Not yet on Android: files arriving while the folder is locked (the drop
// inbox), and the QR way in. The share target seals into an open folder only.
package io.favillakey.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.favillakey.protocol.SealedFolder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

class FolderStore(private val ctx: Context) {
    enum class Phase { ABSENT, LOCKED, OPEN }
    enum class Kind { PDF, IMAGE, TEXT, OTHER }

    class Item(val id: String, var name: String, val size: Long, val added: Long) {
        val ext: String get() = name.substringAfterLast('.', "").lowercase()
        val kind: Kind get() = when (ext) {
            "pdf" -> Kind.PDF
            "jpg", "jpeg", "png", "heic", "heif", "gif", "webp", "bmp" -> Kind.IMAGE
            "txt", "md", "csv", "json", "log", "xml", "yaml", "yml" -> Kind.TEXT
            else -> Kind.OTHER
        }
    }

    var phase by mutableStateOf(Phase.ABSENT)
        private set
    val items = mutableStateListOf<Item>()
    var working by mutableStateOf("")
        private set
    var note by mutableStateOf("")
    var refused by mutableStateOf(false)
    var foreign by mutableStateOf(false)
        private set
    var sealedCount by mutableStateOf(0)
        private set
    var sealedBytes by mutableStateOf(0L)
        private set

    private var key: ByteArray? = null
    private var lastUse = System.currentTimeMillis()
    private val dir = File(ctx.filesDir, "SealedFolder")
    private val filesDir = File(dir, "files")
    private val thumbsDir = File(dir, "thumbs")
    private val wrapFile = File(dir, "folder.key")
    // Files that arrived while the folder was locked (firmware issue #166), as on iPhone: each is sealed at
    // once to the folder's own public key (inbox.key; its private half is sealed under the folder key) and
    // joins the folder at its next open. A locked folder can be added to and never read.
    private val dropsDir = File(dir, "drops")
    private val inboxFile = File(dir, "inbox.key")
    /** Files sealed while the folder was locked, waiting for its next open. */
    var waiting by mutableStateOf(0)
        private set
    /** Favilla's own picker or share sheet is in front until this time: leaving for it does not lock the folder. */
    private var heldUntil = 0L
    private val thumbs = HashMap<String, Bitmap>()

    companion object {
        const val IDLE_MS = 300_000L
        /** How long the folder stays open behind Favilla's own file picker or share sheet. */
        const val HOLD_MS = 120_000L
        const val SHOW_LIMIT = 200L * 1024 * 1024
        const val THUMB_LIMIT = 80L * 1024 * 1024
        private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
        private fun unhex(s: String): ByteArray = ByteArray(s.length / 2) { ((Character.digit(s[it * 2], 16) shl 4) or Character.digit(s[it * 2 + 1], 16)).toByte() }
    }

    init {
        for (d in listOf(filesDir, thumbsDir, dropsDir)) d.mkdirs()
        phase = if (loadWrap() == null) Phase.ABSENT else Phase.LOCKED
        count()
    }

    // ---- behind Favilla's own picker

    /** Favilla is opening its own file picker or share sheet: the folder stays open behind it, for a short while. */
    fun hold() { if (phase == Phase.OPEN) { heldUntil = System.currentTimeMillis() + HOLD_MS; touch() } }
    fun release() { heldUntil = 0 }
    val held: Boolean get() = phase == Phase.OPEN && System.currentTimeMillis() < heldUntil
    /** How long is left of the hold, in milliseconds. */
    val holdLeft: Long get() = maxOf(0, heldUntil - System.currentTimeMillis())

    // ---- the way in for a locked folder

    private fun loadInbox(): SealedFolder.Inbox? = try {
        val lines = inboxFile.readText().trim().split("\n")
        if (lines.size != 2) null else SealedFolder.Inbox(unhex(lines[0]), unhex(lines[1]))
    } catch (e: Exception) { null }

    /** With the folder open: its inbox, made now if it has none (a folder from before this build) or a damaged one. */
    private fun inboxScalar(k: ByteArray): Pair<SealedFolder.Inbox, ByteArray>? {
        loadInbox()?.let { i -> SealedFolder.inboxScalar(i, k)?.let { return i to it } }
        return try {
            val pair = io.favillakey.protocol.P256.generate()
            val raw = (pair.first as java.security.interfaces.ECPrivateKey).s.toByteArray()
            val scalar = ByteArray(32).also { out -> val from = raw.takeLast(32).toByteArray(); from.copyInto(out, 32 - from.size) }
            val made = SealedFolder.makeInbox(k, scalar, pair.second) ?: return null
            if (SealedFolder.inboxScalar(made, k) == null) return null
            inboxFile.writeText(hex(made.pub) + "\n" + hex(made.sealedKey))
            made to scalar
        } catch (e: Exception) { null }
    }

    /** With the folder open: every waiting file joins it. One that does not open stays where it is: nothing is lost. */
    private suspend fun adoptDrops(k: ByteArray): Int {
        val (inbox, scalar) = inboxScalar(k) ?: return 0
        return withContext(Dispatchers.IO) {
            var n = 0
            for (f in dropsDir.listFiles() ?: emptyArray()) {
                val dest = File(filesDir, f.name)
                try {
                    FileInputStream(f).use { input -> FileOutputStream(dest).use { out -> SealedFolder.adoptDrop(input, out, scalar, inbox.pub, k) } }
                    if (readMeta(dest) != null) { f.delete(); n++ } else dest.delete()
                } catch (e: Exception) { dest.delete() }
            }
            n
        }
    }

    fun touch() { lastUse = System.currentTimeMillis() }
    private fun say(s: String, refused: Boolean = false) { note = s; this.refused = refused }

    // ---- the wrap

    private fun loadWrap(): SealedFolder.Wrap? {
        if (!wrapFile.exists()) return null
        return try {
            val lines = wrapFile.readText().trim().split("\n")
            if (lines.size != 2) null else SealedFolder.Wrap(unhex(lines[0]), unhex(lines[1]))
        } catch (e: Exception) { null }
    }

    private fun saveWrap(w: SealedFolder.Wrap): Boolean = try {
        wrapFile.writeText(hex(w.challenge) + "\n" + hex(w.wrap)); true
    } catch (e: Exception) { false }

    private fun count() {
        val all = filesDir.listFiles() ?: emptyArray()
        sealedCount = all.size
        sealedBytes = all.sumOf { it.length() }
        waiting = dropsDir.listFiles()?.size ?: 0
    }

    // ---- open and lock

    class Pending(val wrap: SealedFolder.Wrap?, val challenges: List<ByteArray>)

    fun begin(): Pending {
        say(""); foreign = false
        val w = loadWrap()
        return if (w != null) Pending(w, listOf(w.challenge, SealedFolder.newChallenge()))
        else Pending(null, listOf(SealedFolder.newChallenge()))
    }

    fun failed(why: String) = say(why, true)

    /** The KEY's answers (Bluetooth): open the folder, or make it. */
    suspend fun finish(p: Pending, answers: List<ByteArray>): Boolean {
        if (answers.size != p.challenges.size) { say("The KEY gave no answer.", true); return false }
        if (p.wrap != null) {
            val k = SealedFolder.open(p.wrap, answers[0])
            if (k == null) {
                foreign = true
                say("This KEY does not open this folder. It was sealed with another KEY, or with this KEY before it was set up again. Nothing has been deleted.", true)
                return false
            }
            val fresh = SealedFolder.seal(k, p.challenges[1], answers[1])
            if (fresh != null && SealedFolder.open(fresh, answers[1]) != null) saveWrap(fresh)
            key = k
        } else {
            val k = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
            val w = SealedFolder.seal(k, p.challenges[0], answers[0])
            if (w == null || SealedFolder.open(w, answers[0]) == null || !saveWrap(w)) { say("The folder could not be made on this phone.", true); return false }
            key = k
        }
        phase = Phase.OPEN
        touch()
        val joined = key?.let { adoptDrops(it) } ?: 0
        reload()
        if (joined > 0) say(if (joined == 1) "1 file that arrived while the folder was locked is now in it." else "$joined files that arrived while the folder was locked are now in it.")
        return true
    }

    fun lock() {
        if (phase != Phase.OPEN) return
        key = null; heldUntil = 0; items.clear(); thumbs.clear(); phase = Phase.LOCKED; say(""); count()
    }

    fun lockIfIdle() { if (phase == Phase.OPEN && working.isEmpty() && System.currentTimeMillis() - lastUse > IDLE_MS) lock() }

    /** The owner's own tap, asked twice: every sealed file and the folder key go. */
    fun destroy() {
        key = null; items.clear(); thumbs.clear(); foreign = false
        dir.deleteRecursively(); for (d in listOf(filesDir, thumbsDir, dropsDir)) d.mkdirs()
        phase = Phase.ABSENT; count()
        say("The folder and its files are deleted from this phone.")
    }

    // ---- the list

    private fun fileOf(item: Item) = File(filesDir, item.id)

    private fun readMeta(f: File): SealedFolder.Meta? = try {
        val head = ByteArray(SealedFolder.HEADER_SIZE)
        FileInputStream(f).use { var got = 0; while (got < head.size) { val r = it.read(head, got, head.size - got); if (r < 0) break; got += r } }
        val k = key ?: return null
        SealedFolder.readHeader(head, k)?.second
    } catch (e: Exception) { null }

    suspend fun reload() {
        val k = key ?: return
        val found = withContext(Dispatchers.IO) {
            (filesDir.listFiles() ?: emptyArray()).mapNotNull { f ->
                readMeta(f)?.let { Item(f.name, it.name, it.size, it.added) }
            }
        }
        val sorted = found.sortedWith(compareByDescending<Item> { it.added }.thenBy { it.name })
        items.clear(); items.addAll(sorted); count()
    }

    val strangers: Int get() = if (phase == Phase.OPEN) maxOf(0, sealedCount - items.size) else 0

    // ---- in

    /**
     * Seal files picked or shared. The originals stay. Never silent (firmware issue #166): with the folder
     * open they go straight in; with it locked each is sealed at once to the folder's public key and joins at
     * the next open. Returns the ones that could not be sealed either way (no folder yet, or a folder from
     * before this build that has not been opened since): the caller keeps those for after the next open.
     */
    suspend fun add(uris: List<Uri>): List<Uri> {
        if (uris.isEmpty()) return emptyList()
        release()
        val k = key
        if (k == null) return drop(uris)
        touch()
        var done = 0; val failedNames = ArrayList<String>()
        for ((i, u) in uris.withIndex()) {
            val name = SealedFolder.fitName(nameOf(u))
            working = if (uris.size == 1) "Sealing $name" else "Sealing $name (${i + 1} of ${uris.size})"
            val fileId = SealedFolder.newFileId()
            val dest = File(filesDir, hex(fileId))
            val ok = withContext(Dispatchers.IO) {
                try {
                    val size = sizeOf(u)
                    ctx.contentResolver.openInputStream(u)?.use { input ->
                        FileOutputStream(dest).use { out -> SealedFolder.sealStream(input, out, k, fileId, name, size, System.currentTimeMillis() / 1000) }
                    } ?: return@withContext false
                    readMeta(dest) != null
                } catch (e: Exception) { false }
            }
            if (ok) done++ else { dest.delete(); failedNames.add(name) }
            touch()
        }
        working = ""
        reload()
        report(done, failedNames)
        return emptyList()
    }

    /** The folder is locked: seal each file to its public key. */
    private suspend fun drop(uris: List<Uri>): List<Uri> {
        val inbox = if (phase == Phase.ABSENT) null else loadInbox()
        if (inbox == null) {
            say(if (phase == Phase.ABSENT) "There is no folder yet. Make it with your KEY: the file${if (uris.size == 1) " is" else "s are"} sealed as soon as it opens."
                else "The folder locked before the file${if (uris.size == 1) " was" else "s were"} sealed. Open it with your KEY: ${if (uris.size == 1) "it is" else "they are"} sealed as soon as it opens.", true)
            return uris
        }
        var done = 0; val failedNames = ArrayList<String>()
        for ((i, u) in uris.withIndex()) {
            val name = SealedFolder.fitName(nameOf(u))
            working = if (uris.size == 1) "Sealing $name" else "Sealing $name (${i + 1} of ${uris.size})"
            val dest = File(dropsDir, hex(SealedFolder.newFileId()))
            val ok = withContext(Dispatchers.IO) {
                try {
                    val size = sizeOf(u)
                    ctx.contentResolver.openInputStream(u)?.use { input ->
                        FileOutputStream(dest).use { out -> SealedFolder.dropStream(input, out, inbox.pub, name, size, System.currentTimeMillis() / 1000) }
                    } ?: return@withContext false
                    dest.length() > SealedFolder.DROP_PREFIX + SealedFolder.HEADER_SIZE
                } catch (e: Exception) { false }
            }
            if (ok) done++ else { dest.delete(); failedNames.add(name) }
        }
        working = ""
        count()
        if (failedNames.isEmpty())
            say(if (done == 1) "1 file sealed while the folder is locked. It shows at the next open. The original is still where it was."
                else "$done files sealed while the folder is locked. They show at the next open. The originals are still where they were.")
        else say((if (done > 0) "$done sealed. " else "") + "Not sealed: " + failedNames.joinToString(", ") + ".", true)
        return emptyList()
    }

    private fun report(done: Int, failedNames: List<String>) {
        if (failedNames.isEmpty())
            say(if (done == 1) "1 file sealed. The original is still where it was: delete it there if this should be the only copy."
                else "$done files sealed. The originals are still where they were: delete them there if these should be the only copies.")
        else say((if (done > 0) "$done sealed. " else "") + "Not sealed: " + failedNames.joinToString(", ") + ".", true)
    }

    // ---- out

    /** The plain file in memory, to show it. Nothing is written to disk. */
    suspend fun plain(item: Item): ByteArray? {
        val k = key ?: return null
        touch()
        if (item.size > SHOW_LIMIT) { say("${item.name} is too large to open here. Export it instead.", true); return null }
        return withContext(Dispatchers.IO) {
            try {
                val out = java.io.ByteArrayOutputStream()
                FileInputStream(fileOf(item)).use { SealedFolder.openStream(it, out, k) }
                out.toByteArray()
            } catch (e: Exception) { null }
        }
    }

    /** A plain copy in the cache for the share sheet. Cleared at lock and start. */
    suspend fun export(item: Item): Uri? {
        val k = key ?: return null
        touch()
        working = "Opening ${item.name}"
        val uri = withContext(Dispatchers.IO) {
            try {
                val folder = File(ctx.cacheDir, "SealedExport").also { it.mkdirs() }
                val to = File(folder, item.name)
                FileInputStream(fileOf(item)).use { input -> FileOutputStream(to).use { out -> SealedFolder.openStream(input, out, k) } }
                androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".files", to)
            } catch (e: Exception) { null }
        }
        working = ""
        if (uri == null) say("${item.name} could not be opened for export.", true)
        return uri
    }

    fun cleanExports() { File(ctx.cacheDir, "SealedExport").deleteRecursively() }

    // ---- rename and delete

    suspend fun rename(item: Item, to: String) {
        val k = key ?: return
        touch()
        val fit = SealedFolder.fitName(to)
        val ok = withContext(Dispatchers.IO) {
            try {
                // Re-seal with a new header name: open to a temp, seal back.
                val plain = java.io.ByteArrayOutputStream()
                FileInputStream(fileOf(item)).use { SealedFolder.openStream(it, plain, k) }
                val fileId = unhex(item.id)
                val sealed = SealedFolder.sealData(plain.toByteArray(), k, fileId, fit, item.added) ?: return@withContext false
                File(filesDir, item.id).writeBytes(sealed); true
            } catch (e: Exception) { false }
        }
        if (ok) { items.firstOrNull { it.id == item.id }?.name = fit; reload(); say("") } else say("${item.name} could not be renamed.", true)
    }

    fun delete(items: List<Item>) {
        if (items.isEmpty()) return
        touch()
        val ids = items.map { it.id }.toSet()
        for (item in items) { File(filesDir, item.id).delete(); File(thumbsDir, item.id).delete(); thumbs.remove(item.id) }
        this.items.removeAll { it.id in ids }
        count()
        say(if (items.size == 1) "${items[0].name} is deleted from the folder." else "${items.size} files are deleted from the folder.")
    }

    // ---- small pictures for the list

    suspend fun thumb(item: Item): Bitmap? {
        val k = key ?: return null
        if (item.kind != Kind.IMAGE && item.kind != Kind.PDF) return null
        thumbs[item.id]?.let { return it }
        val kept = File(thumbsDir, item.id)
        val bmp = withContext(Dispatchers.IO) {
            try {
                if (kept.exists()) { SealedFolder.openData(kept.readBytes(), k)?.let { return@withContext BitmapFactory.decodeByteArray(it.second, 0, it.second.size) } }
                if (item.size > THUMB_LIMIT) return@withContext null
                val plain = java.io.ByteArrayOutputStream().also { out -> FileInputStream(fileOf(item)).use { SealedFolder.openStream(it, out, k) } }.toByteArray()
                val small = when (item.kind) {
                    Kind.PDF -> renderPdfFirstPage(plain, 264)
                    Kind.IMAGE -> BitmapFactory.decodeByteArray(plain, 0, plain.size)?.let { scale(it, 264) }
                    else -> null
                } ?: return@withContext null
                val jpeg = java.io.ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, 70, it) }.toByteArray()
                SealedFolder.sealData(jpeg, k, SealedFolder.newFileId(), "thumb", 0)?.let { kept.writeBytes(it) }
                small
            } catch (e: Exception) { null }
        }
        if (phase == Phase.OPEN && bmp != null) thumbs[item.id] = bmp
        return bmp
    }

    private fun scale(b: Bitmap, side: Int): Bitmap {
        val s = side.toFloat() / maxOf(b.width, b.height)
        if (s >= 1f) return b
        return Bitmap.createScaledBitmap(b, (b.width * s).toInt(), (b.height * s).toInt(), true)
    }

    private fun renderPdfFirstPage(pdf: ByteArray, side: Int): Bitmap? {
        val tmp = File.createTempFile("thumb", ".pdf", ctx.cacheDir)
        return try {
            tmp.writeBytes(pdf)
            ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { r ->
                    if (r.pageCount == 0) return null
                    r.openPage(0).use { page ->
                        val s = side.toFloat() / maxOf(page.width, page.height)
                        val bmp = Bitmap.createBitmap(maxOf(1, (page.width * s).toInt()), maxOf(1, (page.height * s).toInt()), Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(android.graphics.Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        bmp
                    }
                }
            }
        } catch (e: Exception) { null } finally { tmp.delete() }
    }

    // ---- file name/size from a content Uri

    private fun nameOf(u: Uri): String {
        try {
            ctx.contentResolver.query(u, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) { val n = c.getString(0); if (!n.isNullOrEmpty()) return n }
            }
        } catch (e: Exception) {}
        return u.lastPathSegment?.substringAfterLast('/') ?: "file"
    }

    private fun sizeOf(u: Uri): Long {
        try {
            ctx.contentResolver.query(u, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) return c.getLong(0)
            }
        } catch (e: Exception) {}
        return 0
    }
}
