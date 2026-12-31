// Ported from OruviaX (https://github.com/MiToverG422/OruviaX), scopes/TranslationOptions.kt,
// commit fda9e95. Copyright (C) MiToverG422. Licensed under AGPL-3.0; see third_party/oruviax.
// Changed for ONextBox: cached DexKit targets, hot reload cleanup and module log.
package com.mi.onextbox.lsp

import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
import com.mi.onextbox.lsp.compat.HotReloadLifecycle
import com.mi.onextbox.lsp.compat.ModernHookRegistry
import com.mi.onextbox.lsp.compat.ModernHookRuntime
import com.mi.onextbox.lsp.compat.ModernReflect
import java.lang.reflect.Field
import java.lang.reflect.Member
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantReadWriteLock
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.result.MethodData

/** Unlocks the inlined 17.4.2 cloud whitelist while the option is on, without changing its entries. */
internal class BrowserAllowAllMap(
    initial: Map<*, *>,
    private val active: () -> Boolean,
) : LinkedHashMap<Any?, Any?>(initial) {
    override fun isEmpty(): Boolean = if (active()) false else super.isEmpty()
    override fun get(key: Any?): Any? =
        super.get(key) ?: if (active() && key is String && key.isNotBlank()) "" else null
}

/**
 * Translate 17.4.2 inlines the helpers that [ScreenTranslationTargets] looks for. Only the
 * groups the older lookup could not find are resolved here.
 */
internal object ScreenTranslationInlinedHooker {
    private const val TAG = "ONextBox-Translation"
    private const val SCREEN = "com.coloros.translate.screen."
    private const val SERVICE = SCREEN + "ScreenTranslationService"
    private const val PAGES = "pages"
    private const val LANDSCAPE = "landscape"
    private const val BROWSER = "browser"
    private const val BROWSER_LOCK = "browser-lock"
    private const val BROWSER_MAPS = "browser-maps"
    private const val GATE = "gate"
    private const val GATE_MAP = "gate-map"
    private const val GATE_REFRESH = "gate-refresh"

    private class Request(var pkg: String = "", var version: Long = 0)

    fun hook(loader: ClassLoader, apkPath: String, key: String, missing: Set<String>) {
        val wanted = missing intersect setOf(PAGES, LANDSCAPE, BROWSER)
        if (wanted.isEmpty()) return
        runCatching {
            val names = wanted.sorted().joinToString("-")
            val targets = HostDexMetadata.members(loader, apkPath, "screen-translation-inlined",
                "translation-inlined:v1:$names") { resolve(it, loader, wanted) }
            fun install(name: String, action: () -> Unit) {
                if (name !in wanted || targets[name].isNullOrEmpty()) return
                runCatching(action)
                    .onSuccess { HookLog.i(TAG, "Translation $name restriction hook installed (inlined layout)") }
                    .onFailure {
                        ModernHookRegistry.unhookPrefix("$key:inlined-$name:")
                        HookLog.w(TAG, "Translation $name hook unavailable; native behavior retained", it)
                    }
            }
            install(PAGES) { pages("$key:inlined-$PAGES", targets.getValue(PAGES)) }
            install(LANDSCAPE) { landscape("$key:inlined-$LANDSCAPE", targets.getValue(LANDSCAPE)) }
            install(BROWSER) {
                val lock = targets.getValue(BROWSER_LOCK).single() as Field
                browserVersions("$key:inlined-$BROWSER", targets, lock)
                if (!targets[GATE].isNullOrEmpty()) browserGate("$key:inlined-$BROWSER", targets, lock)
            }
        }.onFailure { HookLog.w(TAG, "Inlined translation targets unavailable; native behavior retained", it) }
    }

    private fun resolve(dex: DexKitBridge, loader: ClassLoader, wanted: Set<String>): Map<String, List<Member>> {
        val result = linkedMapOf<String, List<Member>>()
        fun group(name: String, required: Boolean = true, action: () -> Map<String, List<Member>>) {
            if (!required) return
            runCatching(action).onSuccess(result::putAll)
                .onFailure { HookLog.w(TAG, "$name inlined targets unavailable; native behavior retained", it) }
        }
        group(PAGES, PAGES in wanted) { mapOf(PAGES to findPages(dex, loader)) }
        group(LANDSCAPE, LANDSCAPE in wanted) { mapOf(LANDSCAPE to findLandscape(dex, loader)) }
        group(BROWSER, BROWSER in wanted) { findBrowser(dex, loader) }
        group(GATE, BROWSER in result) { findGate(dex, loader, result.getValue(BROWSER_LOCK).single() as Field) }
        return result
    }

    private fun strings(dex: DexKitBridge, vararg anchors: String): List<MethodData> =
        dex.findMethod { matcher { usingStrings(*anchors) } }

    /** The first entry is the flag; the rest are the observer callbacks that refresh it. */
    private fun findPages(dex: DexKitBridge, loader: ClassLoader): List<Member> {
        val flag = strings(dex, "screen not support full").flatMap { it.usingFields }.map { it.field }
            .distinctBy { it.descriptor }
            .single { it.className == SERVICE && it.typeName == AtomicBoolean::class.java.name }.getFieldInstance(loader)
        require(Modifier.isStatic(flag.modifiers))
        val entries = ModernReflect.findClass("$SERVICE\$AppSwitchObserver", loader).declaredMethods.filter {
            it.name in setOf("onActivityEnter", "onAppEnter") && it.parameterCount == 1 && !it.isBridge
        }
        require(entries.isNotEmpty())
        return listOf(flag) + entries
    }

    private fun pages(key: String, members: List<Member>) {
        val flag = (members.first() as Field).apply { isAccessible = true }
        fun clear() {
            if (ScreenTranslationSettings.active(ScreenTranslationSettings.ALLOW_RESTRICTED_PAGES))
                runCatching { (flag.get(null) as? AtomicBoolean)?.set(false) }
        }
        members.drop(1).forEachIndexed { index, entry ->
            ModernHookRegistry.installFast("$key:$index", entry as Method) { chain ->
                val result = chain.proceed()
                clear()
                result
            }
            deoptimize(entry)
        }
    }

    /** Compact-layout query, service start and full-screen start, followed by their callers. */
    private fun findLandscape(dex: DexKitBridge, loader: ClassLoader): List<Member> {
        val startup = strings(dex, "onCreate, landscape status, stop self").single {
            it.returnTypeName == "void" && it.paramTypeNames == listOf("android.content.Intent")
        }
        val full = strings(dex, "startFullScreenTranslation, landscape , return").single { it.returnTypeName == "void" }
        require(startup.className == SERVICE)
        fun readsVersion(data: MethodData) = data.invokes.any {
            it.className == "com.oplus.os.OplusBuild" && it.name == "getOplusOSVERSION"
        }
        // With the OS check inlined, both entries ask whether to use the compact screen layout.
        require(readsVersion(startup) && readsVersion(full))
        val shared = full.invokes.mapTo(hashSetOf()) { it.descriptor }
        val query = startup.invokes.distinctBy { it.descriptor }.single {
            it.descriptor in shared && it.returnTypeName == "boolean" &&
                it.paramTypeNames == listOf(Context::class.java.name) && "responsiveUIConfig" in it.usingStrings
        }
        val callers = listOf(startup, full).flatMap { it.callers }.filter { it.isMethod }.distinctBy { it.descriptor }
            .mapNotNull { runCatching { it.getMethodInstance(loader) }.getOrNull() }
        val compact = query.getMethodInstance(loader)
        require(Modifier.isStatic(compact.modifiers))
        return listOf(compact, startup.getMethodInstance(loader), full.getMethodInstance(loader)) + callers
    }

    private fun landscape(key: String, members: List<Member>) {
        fun active() = ScreenTranslationSettings.active(ScreenTranslationSettings.ALLOW_LANDSCAPE)
        val entering = ThreadLocal<Boolean>()
        members.subList(1, 3).forEachIndexed { index, entry ->
            ModernHookRegistry.installFast("$key:entry-$index", entry as Method) { chain ->
                if (active()) entering.during(true) { chain.proceed() } else chain.proceed()
            }
        }
        ModernHookRegistry.installFast("$key:compact", members[0] as Method) { chain ->
            val native = chain.proceed()
            if (active() && entering.get() == true &&
                (chain.getArg(0) as? Context)?.resources?.configuration?.orientation == Configuration.ORIENTATION_LANDSCAPE) false
            else native
        }
        members.drop(1).forEach { deoptimize(it as Method) }
    }

    private fun findBrowser(dex: DexKitBridge, loader: ClassLoader): Map<String, List<Member>> {
        val mapping = strings(dex, " can not find version list").single { it.className.startsWith(SCREEN) }
        require(mapping.name == "invokeSuspend" && "specific_class" in mapping.usingStrings)
        val fields = mapping.usingFields.map { it.field }.distinctBy { it.descriptor }
        val lock = fields.single {
            it.typeName == ReentrantReadWriteLock::class.java.name && it.className.startsWith(SCREEN)
        }
        val reads = mapping.invokes.distinctBy { it.descriptor }
        val version = reads.single { method ->
            method.returnTypeName == "long" && method.paramTypeNames == listOf("java.lang.String") &&
                method.invokes.any { it.className == "android.content.pm.PackageInfo" && it.name == "getLongVersionCode" }
        }
        val request = reads.single {
            it.className == "com.oplus.viewextract.ViewExtractSDK" && it.name == "requestSpecificViewExtract" &&
                it.paramCount == 3 && it.paramTypeNames[1] == Bundle::class.java.name
        }
        // The class also holds the app list and default tables. Keep only the maps this lookup reads.
        val maps = fields.filter { it.className == lock.className }.map { it.getFieldInstance(loader) }
            .filter { Modifier.isStatic(it.modifiers) && Map::class.java.isAssignableFrom(it.type) }
        require(maps.isNotEmpty())
        return mapOf(
            BROWSER to listOf(mapping, version, request).map { it.getMethodInstance(loader) },
            BROWSER_LOCK to listOf(lock.getFieldInstance(loader)),
            BROWSER_MAPS to maps,
        )
    }

    private fun browserVersions(key: String, targets: Map<String, List<Member>>, lock: Field) {
        fun active() = ScreenTranslationSettings.active(ScreenTranslationSettings.UNLOCK_BROWSER)
        val (entry, version, request) = targets.getValue(BROWSER).map { it as Method }
        val versions = ScreenTranslationBrowserVersions(lock.declaringClass,
            targets.getValue(BROWSER_MAPS).mapTo(hashSetOf()) { it.name })
        val current = ThreadLocal<Request>()
        ModernHookRegistry.installFast("$key:entry", entry) { chain ->
            if (active()) current.during(Request()) { chain.proceed() } else chain.proceed()
        }
        ModernHookRegistry.installFast("$key:version", version) { chain ->
            val result = chain.proceed()
            current.get()?.let {
                it.pkg = chain.getArg(0) as? String ?: ""
                it.version = result as? Long ?: 0
            }
            result
        }
        ModernHookRegistry.installFast("$key:request", request) { chain ->
            val read = current.get() ?: return@installFast chain.proceed()
            val source = chain.getArg(1) as? Bundle ?: return@installFast chain.proceed()
            val selected = source.getString("specific_class")
            if (selected.isNullOrBlank() || read.pkg.isBlank() || ScreenTranslationRules.browserClass(
                    selected, read.version, versions.read(read.pkg, read.version, selected)) != "") {
                return@installFast chain.proceed()
            }
            // An empty class keeps the native extractor's automatic WebView discovery.
            val args = chain.args.toTypedArray()
            args[1] = Bundle(source).apply { putString("specific_class", "") }
            chain.proceed(args)
        }
        deoptimize(entry)
    }

    private fun findGate(dex: DexKitBridge, loader: ClassLoader, lock: Field): Map<String, List<Member>> {
        val gate = strings(dex, " not support browser translate, index:").single {
            it.className.startsWith(SCREEN) && it.returnTypeName == "void" && it.paramTypeNames == listOf("boolean")
        }
        val cloud = gate.usingFields.map { it.field }.distinctBy { it.descriptor }.filter {
            it.className == lock.declaringClass.name && it.typeName == LinkedHashMap::class.java.name
        }.map { it.getFieldInstance(loader) }.single { Modifier.isStatic(it.modifiers) && !Modifier.isFinal(it.modifiers) }
        val refresh = strings(dex, "refresh browser white list config ").singleOrNull {
            it.className == lock.declaringClass.name && it.paramCount == 1 && it.isMethod
        }
        return mapOf(
            GATE to listOf(gate.getMethodInstance(loader)),
            GATE_MAP to listOf(cloud),
            GATE_REFRESH to listOfNotNull(refresh?.getMethodInstance(loader)),
        )
    }

    private fun browserGate(key: String, targets: Map<String, List<Member>>, lock: Field) {
        val gate = targets.getValue(GATE).single() as Method
        val cloud = (targets.getValue(GATE_MAP).single() as Field).apply { isAccessible = true }
        lock.isAccessible = true
        fun active() = ScreenTranslationSettings.active(ScreenTranslationSettings.UNLOCK_BROWSER)
        fun replace(change: (Map<*, *>) -> Map<*, *>?) {
            val write = (lock.get(null) as? ReentrantReadWriteLock)?.writeLock() ?: return
            write.lock()
            try {
                (cloud.get(null) as? Map<*, *>)?.let(change)?.let { cloud.set(null, it) }
            } finally {
                write.unlock()
            }
        }
        fun wrap() {
            if (active()) runCatching { replace { if (it is BrowserAllowAllMap) null else BrowserAllowAllMap(it, ::active) } }
                .onFailure { HookLog.w(TAG, "Browser whitelist unavailable", it) }
        }
        // The host must not keep a map owned by a module build that has been replaced.
        HotReloadLifecycle.register("$key:whitelist", detach = {
            runCatching { replace { if (it is BrowserAllowAllMap) LinkedHashMap(it) else null } }
        })
        ModernHookRegistry.installFast("$key:gate", gate) { chain ->
            wrap()
            chain.proceed()
        }
        deoptimize(gate)
        (targets[GATE_REFRESH]?.singleOrNull() as? Method)?.let { refresh ->
            ModernHookRegistry.installFast("$key:refresh", refresh) { chain ->
                val result = chain.proceed()
                wrap()
                result
            }
            deoptimize(refresh)
        }
    }

    private fun deoptimize(method: Method) {
        runCatching { ModernHookRuntime.requireModule().deoptimize(method) }
            .onFailure { HookLog.w(TAG, "Translation caller deoptimization failed", it) }
    }

    private fun <T, R> ThreadLocal<T>.during(value: T, action: () -> R): R {
        val previous = get()
        set(value)
        return try { action() } finally { if (previous == null) remove() else set(previous) }
    }
}
