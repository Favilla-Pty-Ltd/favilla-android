package io.favillakey.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Bringing passwords over from another app (firmware issue #177): the hand-over is FIDO CXF 1.0.
 *  Held to cxf_import_vectors.json, the same file as the iPhone app's Tests/cxf_import_vectors.json. */
class CxfImportTest {
    private val V: Map<String, Any?> by lazy { MiniJson.obj(javaClass.getResource("/cxf_import_vectors.json")!!.readText())!! }
    @Suppress("UNCHECKED_CAST") private fun m(v: Any?) = v as Map<String, Any?>
    private fun n(v: Any?) = (v as Number).toInt()
    private val got by lazy { VaultImport.readCxf(m(V["export"]))!! }

    private fun onKey(records: Int): VaultImport.OnKey {
        val on = VaultImport.OnKey()
        for (p in m(V["onKey"])["pairs"] as List<*>) { val q = m(p); on.pairs.add(VaultImport.key(q["site"] as String, q["user"] as String)) }
        on.records = records
        return on
    }

    @Test fun readsTheHandOver() {
        val e = m(V["expect"])
        assertEquals(e["exporter"], got.exporter)
        assertEquals(n(e["passkeys"]), got.passkeys)
        assertEquals(e["passkeySites"], got.passkeySites)
        assertEquals(n(e["noPassword"]), got.noPassword)
        assertEquals(n(e["other"]), got.other)
        val rows = e["rows"] as List<*>
        assertEquals(rows.size, got.rows.size)
        for ((i, r) in rows.withIndex()) {
            val x = m(r); val g = got.rows[i]
            assertEquals(listOf(x["url"], x["name"], x["user"], x["pass"], x["note"], x["otp"]), listOf(g.url, g.name, g.user, g.pass, g.note, g.otp))
        }
    }

    private fun checkPlan(name: String, records: Int) {
        val e = m(m(V["expect"])[name])
        val p = VaultImport.plan(got.rows, got.exporter, onKey(records))
        assertEquals(e["items"], p.items.map { (if (it.kind == VaultImport.Kind.CODE) "code " else "password ") + it.label })
        assertEquals(e["skipped"], p.skipped.map { listOf(it.label, it.why) })
        val c = m(e["counts"]); val k = p.counts
        assertEquals(listOf(n(c["passwords"]), n(c["codes"]), n(c["already"]), n(c["noFit"]), n(c["noRoom"]), n(c["leftOut"])), listOf(k.passwords, k.codes, k.already, k.noFit, k.noRoom, k.leftOut))
        assertEquals(e["summary"], KeyMenu.Import.summary(k.passwords, k.codes, k.already, k.noFit, k.noRoom))
        if (name == "plan") {
            assertEquals(e["bankNote"], p.items.first { it.site == "bank.example" }.note)
            val code = p.items.first { it.kind == VaultImport.Kind.CODE && it.site == "mail.example.org" }; val mc = m(e["mailCode"])
            assertEquals(n(mc["digits"]), code.digits); assertEquals(n(mc["period"]), code.period)
            assertEquals(mc["secretHex"], code.secret.joinToString("") { "%02x".format(it) })
            // A code goes as IMPORT_ITEM kind 0x02, under the same site string as its login.
            val gh = p.items.filter { it.site == "github.com" }
            assertEquals(listOf(0x01, 0x02), gh.map { it.body()[0].toInt() })
        }
    }

    @Test fun plansWhatGoes() = checkPlan("plan", n(m(V["onKey"])["records"]))
    @Test fun saysWhenTheKeyIsFull() = checkPlan("planFull", n(m(V["full"])["records"]))

    @Test fun passkeysNeverBecomeRows() {
        assertTrue(got.rows.none { it.name == "Passkey only" })
        assertTrue(got.rows.none { it.pass.contains("not-a-real-key") || it.note.contains("not-a-real-key") || it.otp.contains("not-a-real-key") })
    }

    @Test fun oneAccountAloneAndPlainStrings() {
        val g = VaultImport.readCxf("""{"items":[{"title":"Plain","scope":{"urls":["https://plain.example"]},"credentials":[{"type":"basic-auth","username":"u","password":"p"}]}]}""")
        assertNotNull(g); assertEquals(1, g!!.rows.size); assertEquals(listOf("u", "p"), listOf(g.rows[0].user, g.rows[0].pass))
    }

    @Test fun refusesWhatIsNotCxf() {
        assertNull(VaultImport.readCxf("not json"))
        assertNull(VaultImport.readCxf("""{"hello":1}"""))
        assertNull(VaultImport.readCxf("[".repeat(5000)))
        assertNull(VaultImport.readCxf("""{"accounts":""" + "[".repeat(200) + "]".repeat(200) + "}"))
        assertEquals(0, VaultImport.readCxf("""{"accounts":[{"items":[7,"x",{"credentials":"no"}]}]}""")!!.rows.size)
    }

    @Test fun theWords() {
        val I = KeyMenu.Import
        assertEquals("Bring your passwords", I.TITLE); assertEquals("Straight from the password app you use now. No files.", I.LINE)
        assertEquals("Not now", I.NOT_NOW); assertEquals("From another app", I.FROM_APP); assertEquals("From a file", I.FROM_FILE)
        assertEquals("A CSV export, if the other app has no direct way", I.FILE_LINE)
        assertEquals("First put your KEY in VAULT, with its PIN in.", I.NEED_VAULT)
        assertEquals("Passkeys do not come across. Your KEY makes its own: sign in with the password, then add a new passkey on the site.", I.PASSKEYS)
        assertEquals("Your passwords are still in the old app. Check a few on your KEY and make a vault backup before you delete them there.", I.STILL_THERE)
        assertEquals("The file still has every password in it. Delete it.", I.FILE_STILL)
        assertEquals("No app on this phone offers its passwords this way. Use a file instead.", I.NO_APP)
        assertEquals(listOf("Open Passwords", "Tap the three dots", "Export Data to Another App", "Choose Favilla"), I.iphoneSteps)
        assertEquals("1Password, Bitwarden and Chrome have their own export: look for Export in their settings.", I.IPHONE_OTHERS)
        assertEquals("Pick the app and approve. Your KEY asks for its PIN once.", I.appLine(true))
        assertEquals("The old app hands them to Favilla. Your KEY asks for its PIN once.", I.appLine(false))
        assertEquals("1 login to bring.", I.summary(1, 0, 0, 0, 0))
        assertEquals("2 logins and 1 sign-in code to bring. 3 already on your KEY. 2 do not fit.", I.summary(2, 1, 3, 2, 0))
        assertEquals("1 site had a passkey", I.passkeySites(1)); assertEquals("4 sites had a passkey", I.passkeySites(4))
    }
}
