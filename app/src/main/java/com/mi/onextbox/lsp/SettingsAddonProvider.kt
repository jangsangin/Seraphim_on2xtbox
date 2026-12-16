package com.mi.onextbox.lsp

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import com.mi.onextbox.ui.common.AppLogStore
import android.os.Process
import com.mi.onextbox.lsp.SettingsAddonContract as C

/** Serves the add-on pages drawn inside the native Settings app; only Settings (and this app) may call it. */
class SettingsAddonProvider : ContentProvider() {
    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val app = requireNotNull(context).applicationContext
        val uid = Binder.getCallingUid()
        if (uid != Process.myUid() && uid != app.packageManager.getPackageUid(C.SETTINGS_PACKAGE, 0))
            throw SecurityException("Only Settings may use the ONextBox add-on pages")
        val identity = Binder.clearCallingIdentity()
        try {
            return when (method) {
                C.METHOD_PAGE -> SettingsAddonPages.pageBundle(app, arg ?: C.PAGE_MAIN)
                C.METHOD_SET -> {
                    val key = arg ?: return null
                    @Suppress("DEPRECATION")
                    SettingsAddonPages.set(app, key, extras?.get(C.VALUE)).toBundle()
                }
                C.METHOD_ACTION -> SettingsAddonPages.action(app, arg ?: return null).toBundle()
                C.METHOD_ARTWORK -> SettingsAddonPages.artwork(app, arg ?: return null, extras).toBundle()
                else -> null
            }
        } catch (error: Exception) {
            AppLogStore.w("SettingsAddon", "provider $method($arg) failed" + ": " + error)
            return SettingsAddonResult(false, refresh = true).toBundle()
        } finally {
            Binder.restoreCallingIdentity(identity)
        }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = throw UnsupportedOperationException()
}
