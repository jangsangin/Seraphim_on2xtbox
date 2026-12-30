package com.mi.onextbox.lsp

import android.content.Context
import android.os.Process
import com.mi.onextbox.ui.common.AppLogStore
import com.topjohnwu.superuser.Shell
import dev.glass.soundbar.PanelSettings
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.w3c.dom.Element
import org.xml.sax.InputSource

/** Copies the glass options of the stand-alone Op15-c2s (ColorGlass) app, so both draw the same glass. */
internal object ColorGlassImport {
    const val PACKAGE = "io.github.sultlus.colorglass"

    fun installed(context: Context) = dataDir(context) != null

    /** Off the main thread. Throws when there is nothing to read, and then no option changes. */
    fun run(context: Context, fromFile: Boolean) {
        val values = if (fromFile) {
            // The app exports through the system file picker, so the file can be in any shared folder.
            val media = "/data/media/${Process.myUid() / 100_000}"
            parseJson(root("f=\$(find $media -maxdepth 4 -name 'colorglass-config*.json' -not -path '$media/Android/*' " +
                "-exec ls -t {} + 2>/dev/null | head -n 1); [ -n \"\$f\" ] && cat \"\$f\""))
        } else {
            val path = "${checkNotNull(dataDir(context)) { "ColorGlass is not installed" }}/shared_prefs/panel.xml"
            // An app's root shell may not see other apps' folders. The view of init always does.
            parse(root("cat '/proc/1/root$path' 2>/dev/null || cat '$path'"))
        }
        AppLogStore.i("ColorGlass", "Imported ${values.size} values, file=$fromFile")
        ColorGlassSettings.save(context, PanelSettings.fromValues(values))
    }

    private fun root(command: String): String {
        val result = Shell.cmd(command).exec()
        check(result.isSuccess) { "ColorGlass settings are unreadable: ${result.err.joinToString()}" }
        return result.out.joinToString("\n")
    }

    /** The file that ColorGlass exports. A number takes the type of the option it belongs to. */
    fun parseJson(json: String): Map<String, Any?> {
        val types = PanelSettings().toValues()
        val values = HashMap<String, Any?>()
        for ((key, item) in Json.parseToJsonElement(json).jsonObject) {
            if (key !in types || item is JsonNull) continue
            val value = item.jsonPrimitive
            values[key] = when (types[key]) {
                is Boolean -> value.boolean
                is Float -> value.float
                is String -> value.content
                else -> value.int // colours have no default
            }
        }
        check(values.isNotEmpty()) { "Not a ColorGlass settings file" }
        return values
    }

    /** Android's own preference file format, limited to the types that the options use. */
    fun parse(xml: String): Map<String, Any?> {
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(InputSource(StringReader(xml))).documentElement
        val values = HashMap<String, Any?>()
        for (index in 0 until root.childNodes.length) {
            val item = root.childNodes.item(index) as? Element ?: continue
            val value = item.getAttribute("value")
            values[item.getAttribute("name")] = when (item.tagName) {
                "boolean" -> value.toBooleanStrict()
                "int" -> value.toInt()
                "float" -> value.toFloat()
                "string" -> item.textContent
                else -> continue
            }
        }
        check(values.isNotEmpty()) { "ColorGlass has no saved settings" }
        return values
    }

    private fun dataDir(context: Context): String? =
        runCatching { context.packageManager.getApplicationInfo(PACKAGE, 0).dataDir }.getOrNull()
}
