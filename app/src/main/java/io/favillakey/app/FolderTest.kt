package io.favillakey.app

import android.net.Uri
import android.util.Log
import kotlinx.coroutines.launch
import java.io.File

/**
 * Debug builds only: the sealed folder across an activity stop and start (firmware issue #166), driven by
 * scripts/folder_test.sh on the emulator. No KEY: the answers a KEY would give are fixed bytes kept here.
 * Each step writes one line, "FVTEST <step> ...", that the script checks.
 */
object FolderTest {
    private var answers = listOf(ByteArray(32) { 7 })
    private var n = 0

    private fun file(m: AppModel): Uri {
        val f = File(m.appContext.cacheDir, "foldertest-${++n}.txt")
        f.writeText("sealed folder test $n")
        return Uri.fromFile(f)
    }
    private fun say(step: String, m: AppModel) =
        Log.i("Favilla", "FVTEST $step phase=${m.folder.phase} items=${m.folder.items.size} waiting=${m.folder.waiting} left=${m.pendingShares.size} refused=${m.folder.refused}")

    fun step(m: AppModel, step: String) {
        m.scope.launch {
            when (step) {
                // A new folder, open.
                "make" -> { m.folder.destroy(); val p = m.folder.begin(); answers = p.challenges.map { c -> ByteArray(32) { (c[it].toInt() xor 0x5a).toByte() } }; m.folder.finish(p, answers); m.folderShown = true; m.screen = Screen.Vault }
                // As the KEY would: the answer to each challenge is the challenge with every byte flipped by 0x5a.
                "open" -> { val p = m.folder.begin(); m.folder.finish(p, p.challenges.map { c -> ByteArray(32) { (c[it].toInt() xor 0x5a).toByte() } }) }
                // What ADD FILES does before the picker opens.
                "hold" -> m.folder.hold()
                // What the picker's answer does.
                "add" -> m.sealFolderFiles(listOf(file(m)))
                "add2" -> m.onShared(listOf(file(m), file(m)))
            }
            kotlinx.coroutines.delay(1500)
            say(step, m)
        }
    }
}
