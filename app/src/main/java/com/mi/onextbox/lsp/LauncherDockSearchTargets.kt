package com.mi.onextbox.lsp

import android.content.ComponentName
import android.content.Context
import android.database.ContentObserver
import android.view.animation.Interpolator
import java.lang.reflect.Modifier

internal class LauncherDockSearchTargets(val loader: ClassLoader) {
    companion object {
        const val SETTINGS_FRAGMENT = "com.android.launcher.settings.c"
        private const val GOOGLE_WIDGET = "com.google.android.googlequicksearchbox.SearchWidgetProvider"
    }

    val domesticProbe = LauncherDexResolver.method(loader, "search-domestic-provider") { dex ->
        dex.findMethod {
            matcher { usingStrings("readSupportBottomSearchFromBrowser: mBrowserSupportBottomSearch: ")
                paramTypes(Context::class.java.name); returnType = "boolean" }
        }.single()
    }
    val domestic = domesticProbe.declaringClass
    val exportProbe = LauncherDexResolver.method(loader, "search-google-provider") { dex ->
        dex.findMethod {
            matcher { usingStrings("updateSupportQsbWidgetFlag: mSupportQsbWidgetFlag=")
                paramTypes(Context::class.java.name); returnType = "void" }
        }.single()
    }
    val export = exportProbe.declaringClass
    val base = domestic.superclass.also { require(it == export.superclass && it != Any::class.java) }
    val manager = LauncherDexResolver.type(loader, "search-manager") { dex ->
        dex.findMethod {
            matcher { usingStrings("BottomSearchManager"); paramTypes(); returnType = "java.lang.String" }
        }.single { it.name == "getLogTag" }.className
    }
    val proxy = manager.declaredFields.single { Modifier.isStatic(it.modifiers) && it.type == base }
        .apply { require(!Modifier.isFinal(modifiers)); isAccessible = true }
    val saveSwitch = LauncherDexResolver.method(loader, "search-save-switch") { dex ->
        dex.findMethod {
            matcher { usingStrings("putInt LAUNCHER_SEARCH_SWITCH value: ")
                paramTypes(Context::class.java.name, "int", "boolean"); returnType = "void" }
        }.single()
    }
    val utils = saveSwitch.declaringClass
    val region = LauncherDexResolver.field(loader, "search-region") { dex ->
        requireNotNull(dex.getMethodData(saveSwitch)).usingFields.map { it.field }.distinctBy { it.descriptor }.single {
            it.typeName == "boolean" && Modifier.isStatic(it.modifiers) && it.className != utils.name
        }
    }
    val domesticSchedule = LauncherDexResolver.method(loader, "search-domestic-schedule") { dex ->
        dex.findMethod {
            matcher { declaredClass = domestic.name; usingStrings("interruptAddOrDelete: rus force disabled, interrupt=true")
                paramTypes("com.android.launcher3.Launcher", "boolean"); returnType = "void" }
        }.single()
    }
    val jumpSettings = LauncherDexResolver.method(loader, "search-google-settings") { dex ->
        dex.findMethod { matcher { usingStrings("jumpToTaskBarSearchPage: error="); returnType = "void" } }.single()
    }
    // Only the settings page needs these; a miss there must not take the bar itself down.
    val nativeListener by lazy { LauncherDexResolver.type(loader, "search-settings-listener") { dex ->
        requireNotNull(dex.getMethodData(jumpSettings)).callers.single {
            it.returnTypeName == "boolean" && it.paramTypeNames == listOf("androidx.preference.Preference") &&
                (it.usingFields.any { reference -> reference.field.className == SETTINGS_FRAGMENT } ||
                    it.invokes.any { call -> call.className == SETTINGS_FRAGMENT })
        }.className
    } }

    // R8 renames these members between launcher builds (17.6.3 and 17.6.5 share almost none), so
    // every one of them is told apart by its shape or by what its code uses, never by its name.

    /** utils: is the bar switched on? */
    val switchedOn = utils.declaredMethods.single {
        Modifier.isStatic(it.modifiers) && it.returnType == java.lang.Boolean.TYPE &&
            it.parameterTypes.contentEquals(arrayOf(Context::class.java))
    }.apply { isAccessible = true }

    /** manager: supported and switched on. */
    val barEnabled = LauncherDexResolver.method(loader, "search-bar-enabled") { dex ->
        dex.findMethod {
            matcher { declaredClass = manager.name; paramTypes(Context::class.java.name); returnType = "boolean" }
        }.single { method -> method.invokes.any { it.className == utils.name && it.name == switchedOn.name &&
            it.paramTypeNames == listOf(Context::class.java.name) && it.returnTypeName == "boolean" } }
    }

    /** base: adds or removes the bar once the user is unlocked. */
    val refreshBar = base.declaredMethods.single {
        !Modifier.isStatic(it.modifiers) && !Modifier.isAbstract(it.modifiers) && it.returnType == Void.TYPE &&
            it.parameterTypes.contentEquals(arrayOf(loader.loadClass("com.android.launcher3.Launcher"), java.lang.Boolean.TYPE))
    }.apply { isAccessible = true }

    val exportComponent = export.declaredFields.single {
        !Modifier.isStatic(it.modifiers) && it.type == ComponentName::class.java
    }.apply { isAccessible = true }
    val exportTag = export.declaredFields.single {
        !Modifier.isStatic(it.modifiers) && it.type == String::class.java
    }.apply { isAccessible = true }

    /** The Google app's own search widget, as opposed to its second provider and Chrome's. */
    fun defaultComponent(): ComponentName = export.declaredFields.filter {
        Modifier.isStatic(it.modifiers) && it.type == ComponentName::class.java
    }.map { it.isAccessible = true; it.get(null) as ComponentName }.single { it.className == GOOGLE_WIDGET }

    /** Companion of the export bar and its "selected search engine changed" method. */
    val engineOwner = export.declaredFields.single { field ->
        Modifier.isStatic(field.modifiers) && field.type.classLoader == export.classLoader &&
            !ContentObserver::class.java.isAssignableFrom(field.type) && engineSetters(field.type).size == 1
    }.apply { isAccessible = true }
    val engineChanged = engineSetters(engineOwner.type).single().apply { isAccessible = true }

    private fun engineSetters(type: Class<*>) = type.declaredMethods.filter {
        !Modifier.isStatic(it.modifiers) && it.returnType == Void.TYPE &&
            it.parameterTypes.contentEquals(arrayOf(String::class.java))
    }

    fun domesticAllowed() = domestic.declaredMethods.single {
        !Modifier.isStatic(it.modifiers) && it.returnType == java.lang.Boolean.TYPE &&
            it.parameterTypes.contentEquals(arrayOf(loader.loadClass("com.android.launcher.Launcher")))
    }.apply { isAccessible = true }

    val applicationContext = loader.loadClass("com.android.common.LauncherApplication").declaredFields.single {
        Modifier.isStatic(it.modifiers) && it.type == Context::class.java
    }.apply { isAccessible = true }

    fun support(type: Class<*>) = type.declaredMethods.single {
        it != domesticProbe && !Modifier.isStatic(it.modifiers) && it.returnType == java.lang.Boolean.TYPE &&
            it.parameterTypes.contentEquals(arrayOf(Context::class.java))
    }.apply { isAccessible = true }

    fun cached(international: Boolean) = (if (international) export else domestic).declaredFields.single {
        !Modifier.isStatic(it.modifiers) && it.type == Integer.TYPE
    }.apply { isAccessible = true }

    fun mutex(type: Class<*>) = type.declaredFields.single {
        !Modifier.isStatic(it.modifiers) && it.type.name.startsWith("kotlinx.coroutines.sync.")
    }.apply { isAccessible = true }

    fun domesticInterpolator() = domestic.declaredFields.single {
        !Modifier.isStatic(it.modifiers) && Interpolator::class.java.isAssignableFrom(it.type)
    }.apply { isAccessible = true }

    fun exportObserver() = export.declaredFields.single {
        Modifier.isStatic(it.modifiers) && ContentObserver::class.java.isAssignableFrom(it.type)
    }.apply { isAccessible = true }

    val dispatch by lazy { LauncherDexResolver.method(loader, "search-coroutine-dispatch") { dex ->
        requireNotNull(dex.getMethodData(domesticSchedule)).invokes.single {
            it.paramCount == 5 && it.paramTypeNames.takeLast(3) ==
                listOf("kotlinx.coroutines.CoroutineStart", "kotlin.jvm.functions.Function2", "int")
        }
    } }
    val coroutineScope by lazy { LauncherDexResolver.method(loader, "search-lifecycle-scope") { dex ->
        requireNotNull(dex.getMethodData(domesticSchedule)).invokes.single {
            it.paramCount == 1 && it.className.startsWith("androidx.lifecycle.") &&
                dispatch.parameterTypes[0].isAssignableFrom(HostClassLookup.load(it.returnTypeName, false, loader))
        }
    } }
}
