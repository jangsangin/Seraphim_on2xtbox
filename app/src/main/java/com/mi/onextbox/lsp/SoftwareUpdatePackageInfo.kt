package com.mi.onextbox.lsp

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteException
import android.net.Uri
import android.os.CancellationSignal

internal data class SoftwareUpdatePackageInfo(
    val name: String,
    val version: String,
    val type: Int,
    val bytes: Long,
    val checksum: String,
    val links: List<String>,
    val downloadLinks: List<String> = emptyList(),
    val linkFailures: List<SoftwareUpdateLinkFailure> = emptyList(),
)

internal object SoftwareUpdatePackageReader {
    fun read(context: Context, cancellation: CancellationSignal): List<SoftwareUpdatePackageInfo> {
        val columns = arrayOf("package_name", "version_name", "type", "size", "md5", "url", "active_url")
        fun query(projection: Array<String>) = context.contentResolver.query(
            Uri.parse("content://com.oplus.ota/pkgList?no_notify=1"), projection, null, null, "_id ASC", cancellation,
        )?.use { rows(it, cancellation) } ?: error("Updater package cache unavailable")
        return try {
            query(columns)
        } catch (error: RuntimeException) {
            // Older updaters have no active_url column and fail on the query or on the first row.
            if (error !is IllegalArgumentException && error !is SQLiteException) throw error
            query(columns.dropLast(1).toTypedArray())
        }
    }

    private fun rows(cursor: Cursor, cancellation: CancellationSignal): List<SoftwareUpdatePackageInfo> {
        val active = cursor.columnCount > 6
        val result = arrayListOf<SoftwareUpdatePackageInfo>()
        while (result.size < 128 && cursor.moveToNext()) {
            cancellation.throwIfCanceled()
            val links = listOfNotNull(
                SoftwareUpdateRules.validDownloadUrl(if (active) cursor.getString(6) else null),
                SoftwareUpdateRules.validDownloadUrl(cursor.getString(5)),
            ).distinct()
            result += SoftwareUpdatePackageInfo(
                cursor.getString(0).orEmpty(), cursor.getString(1).orEmpty(), cursor.getInt(2),
                cursor.getLong(3).coerceAtLeast(0), cursor.getString(4).orEmpty(), links,
            )
        }
        return result
    }
}
