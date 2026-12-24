package app.moonrake

import android.content.Context
import app.moonrake.core.alerts.AlertKind
import app.moonrake.core.alerts.AlertMemory
import app.moonrake.core.alerts.WatchedJob
import app.moonrake.core.net.Endpoint
import app.moonrake.data.KeyVault
import app.moonrake.data.Sealer
import app.moonrake.data.Settings
import app.moonrake.data.SettingsStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.GeneralSecurityException
import javax.crypto.AEADBadTagException

class DataTest : AppTest() {
    private val key = "0123456789abcdef0123456789abcdef"

    @Test fun `settings survive a restart`() {
        val prefs = app.getSharedPreferences("test", Context.MODE_PRIVATE)
        assertEquals("a fresh install: nothing set up, no alerts, no background check", Settings(), SettingsStore(prefs).now)
        val all = Settings(
            Endpoint("printer.tail1234.ts.net", 443, true), alerts = true, alertsOffered = true, alertFinished = false, alertAttention = false, alertFailed = false,
            backgroundCheck = true, favorites = setOf("PRINT_START", "M600"), hideTemperatures = false,
        )
        SettingsStore(prefs).update { all }
        assertEquals(all, SettingsStore(prefs).now)
        SettingsStore(prefs).update { it.copy(endpoint = null) }
        assertNull(SettingsStore(prefs).now.endpoint)
    }

    @Test fun `which alerts are wanted`() {
        assertTrue("none without the main switch", AlertKind.entries.none { Settings(backgroundCheck = true).wants(it) })
        assertEquals(AlertKind.entries - AlertKind.Started, AlertKind.entries.filter { Settings(alerts = true).wants(it) })
        assertTrue(Settings(alerts = true, backgroundCheck = true).wants(AlertKind.Started))
    }

    @Test fun `the API key is encrypted and stays out of backups`() {
        assertTrue(graph.vault.write("  $key\n"))
        assertEquals(key, graph.vault.read())
        assertEquals(key, graph.target?.apiKey)
        val holding = app.dataDir.walkTopDown().filter { it.isFile }.filter { key in it.readText(Charsets.ISO_8859_1) }.toList()
        assertEquals("nowhere in plain text", emptyList<File>(), holding)
        val file = app.noBackupFilesDir.listFiles()!!.single { it.name == "api-key" }
        file.writeText("damaged beyond repair") // With the test's cipher this still decodes, so check the real failure below.
        assertTrue(graph.vault.write(""))
        assertFalse(graph.vault.present)
        assertNull(graph.vault.read())
    }

    private class Broken(private val why: Exception) : Sealer {
        override fun seal(plain: ByteArray): ByteArray = throw why
        override fun open(sealed: ByteArray): ByteArray = throw why
    }

    @Test fun `a key that cannot be stored is dropped, not kept in the open`() {
        val file = File(app.noBackupFilesDir, "other")
        assertFalse(KeyVault(file, Broken(GeneralSecurityException("no keystore"))).write(key))
        assertFalse(file.exists())
    }

    @Test fun `a key is forgotten only when nothing can read it any more`() {
        val file = File(app.noBackupFilesDir, "other")
        assertTrue(KeyVault(file, TestSealer).write(key))
        assertNull(KeyVault(file, Broken(GeneralSecurityException("busy"))).read())
        assertEquals("a keystore in trouble recovers", key, KeyVault(file, TestSealer).read())
        assertNull(KeyVault(file, Broken(AEADBadTagException("sealed with an entry that is gone"))).read())
        assertFalse(file.exists())
    }

    @Test fun `only the settings are backed up`() {
        for (rules in listOf(R.xml.backup_rules, R.xml.data_extraction_rules)) {
            val included = ArrayList<String>()
            val x = app.resources.getXml(rules)
            while (x.next() != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) if (x.eventType == org.xmlpull.v1.XmlPullParser.START_TAG && x.name == "include") {
                included += x.getAttributeValue(null, "domain") + "/" + x.getAttributeValue(null, "path")
            }
            assertEquals(setOf("sharedpref/settings.xml"), included.toSet())
        }
        graph.alerts // Has a file of its own, which is not part of it.
        assertTrue(File(app.dataDir, "shared_prefs/settings.xml").exists() || app.getSharedPreferences("settings", Context.MODE_PRIVATE).contains("host"))
    }

    @Test fun `another printer starts with a clean slate`() {
        val prefs = app.getSharedPreferences("alerts", Context.MODE_PRIVATE)
        fun remember() = prefs.edit().putString("memory", AlertMemory(WatchedJob("bracket_v4.gcode", 1.0)).encode()).commit()
        remember()
        graph.use(graph.settings.now.endpoint!!)
        assertEquals("the same one again", "bracket_v4.gcode", graph.alerts.waiting.job?.file)
        graph.use(Endpoint("127.0.0.1", 9))
        assertNull(graph.alerts.waiting.job)
    }
}
