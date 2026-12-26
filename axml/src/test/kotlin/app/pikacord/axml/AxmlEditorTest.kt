package app.pikacord.axml

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AxmlEditorTest {
    /**
     * Runs against a real AndroidManifest.xml extracted from Discord's base.apk when CI
     * provides -Daxml.fixture=... (see .github/workflows/axml-test.yml). No-op otherwise.
     */
    @Test
    fun patchesRealDiscordManifest() {
        val fixture = System.getProperty("axml.fixture") ?: return
        val original = File(fixture).readBytes()
        val editor = AxmlEditor(original)

        val oldPkg = editor.attrValue("manifest", "package")
        assertNotNull("manifest package missing", oldPkg)
        val oldApp = editor.attrValue("application", "name")
        assertNotNull("application name missing", oldApp)
        println("fixture: package=$oldPkg application=$oldApp elements=${editor.hasElement("application")}")

        editor.renameManifest(
            oldPkg = oldPkg!!,
            newPkg = "app.pikacord",
            wrapperApplication = "app.pikacord.LoaderApplication",
            newLabel = "Pikacord"
        )
        val patched = editor.toByteArray()
        System.getProperty("axml.out")?.let { File(it).writeBytes(patched) }

        // Our own re-parse must see every change ...
        val check = AxmlEditor(patched)
        assertEquals("app.pikacord", check.attrValue("manifest", "package"))
        assertEquals("app.pikacord.LoaderApplication", check.attrValue("application", "name"))
        assertEquals("Pikacord", check.attrValue("application", "label"))

        // ... and no permission/authority string may still claim the old package.
        val raw = String(patched, Charsets.ISO_8859_1)
        assertFalse("old package leaked into patchable strings", raw.contains("$oldPkg.fat_client_host"))
        assertTrue("patched size sane", patched.size >= original.size)
        // uses-permission requests must follow the renamed declared permission.
        val rawStr = String(patched, Charsets.ISO_8859_1)
        assertFalse("stale uses-permission for old pkg", rawStr.contains("$oldPkg.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"))
        assertTrue("renamed uses-permission present", rawStr.contains("app.pikacord.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"))
        println("patched manifest: old=${original.size}B new=${patched.size}B")
    }
}
