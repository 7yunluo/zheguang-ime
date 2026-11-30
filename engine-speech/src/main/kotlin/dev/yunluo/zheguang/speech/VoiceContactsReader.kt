package dev.yunluo.zheguang.speech

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import dev.yunluo.zheguang.core.ContactNameExtractor

/**
 * 读取系统通讯录里的中文联系人名字（仅在已授 `READ_CONTACTS` 权限时生效）。
 *
 * 按星标与联系频次降序排列，用于离线语音纠错与 X-ASR 热词的最高优先级人名集合。
 */
object VoiceContactsReader {

    private const val DEFAULT_LIMIT = 300

    fun hasPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) ==
            PackageManager.PERMISSION_GRANTED

    fun readContactNames(context: Context, limit: Int = DEFAULT_LIMIT): List<String> {
        if (!hasPermission(context) || limit <= 0) return emptyList()
        return runCatching {
            val rawNames = ArrayList<String>()
            val projection = arrayOf(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY)
            val sortOrder =
                "${ContactsContract.Contacts.STARRED} DESC, " +
                    "${ContactsContract.Contacts.TIMES_CONTACTED} DESC, " +
                    "${ContactsContract.Contacts.DISPLAY_NAME_PRIMARY} ASC"
            context.contentResolver.query(
                ContactsContract.Contacts.CONTENT_URI,
                projection,
                null,
                null,
                sortOrder,
            )?.use { cursor ->
                val nameCol = cursor.getColumnIndex(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY)
                if (nameCol >= 0) {
                    while (cursor.moveToNext()) {
                        val name = cursor.getString(nameCol)
                        if (!name.isNullOrBlank()) rawNames.add(name)
                    }
                }
            }
            ContactNameExtractor.extractChineseNames(rawNames, limit)
        }.getOrDefault(emptyList())
    }
}
