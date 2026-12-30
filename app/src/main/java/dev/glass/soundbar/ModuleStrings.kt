package dev.glass.soundbar

import com.mi.onextbox.BuildConfig
import android.content.Context
import androidx.annotation.StringRes

/**
 * Reads this APK's strings from inside a hooked process such as SystemUI, whose own context cannot
 * resolve our R.string ids. The language follows the system through the host's current locales.
 */
internal object ModuleStrings {
    // Holding the first package context keeps ids matched to the APK this code was loaded from.
    @Volatile private var moduleContext: Context? = null

    fun get(host: Context, @StringRes id: Int, vararg args: Any): String = runCatching {
        localized(host).getString(id, *args)
    }.getOrElse {
        ModuleDebugLog.w("GlassSoundbar", "Module string unavailable", it)
        args.joinToString()
    }

    private fun localized(host: Context): Context {
        val module = moduleContext
            ?: host.createPackageContext(BuildConfig.APPLICATION_ID, 0).also { moduleContext = it }
        val locales = host.resources.configuration.locales
        if (module.resources.configuration.locales == locales) return module
        return module.createConfigurationContext(
            android.content.res.Configuration(module.resources.configuration).apply { setLocales(locales) },
        ).also { moduleContext = it }
    }
}
