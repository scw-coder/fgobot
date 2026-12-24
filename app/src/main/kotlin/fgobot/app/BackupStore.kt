package fgobot.app

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore

object BackupStore {

    data class Entry(val uri: Uri, val name: String, val size: Long)

    /** 写整库备份：同名文件在就覆写，不在就新建。返回实际写成的文件名。 */
    fun writeBackup(context: Context, text: String): String {
        val existing = find(context, BackupFiles.BACKUP_NAME)
        if (existing != null && overwrite(context, existing.uri, text)) return existing.name
        return create(context, BackupFiles.BACKUP_NAME, text)
    }

    /** 写单条导出。名字由 [BackupFiles.singleName] 定，重名时 MediaStore 自动加「(1)」。 */
    fun writeSingle(context: Context, name: String, text: String): String = create(context, name, text)

    fun read(context: Context, uri: Uri): String =
        context.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
            ?: throw java.io.IOException("读不到这个文件")

    /** 备份目录里由本 App 生成的文件，新的排前面。 */
    fun list(context: Context): List<Entry> {
        val out = mutableListOf<Entry>()
        context.contentResolver.query(
            collection(),
            arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.SIZE,
            ),
            // 带尾斜杠再跟 `%`：MediaStore 存的值是 "Download/fgobot/"，`%` 能匹配空串，
            // 所以这条既命中目录本身，又不会顺带把 "Download/fgobot2/" 那种同前缀的目录捞进来。
            "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
            arrayOf("${BackupFiles.DIR}/%"),
            "${MediaStore.MediaColumns.DATE_MODIFIED} DESC",
        )?.use { c ->
            val idCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
            val nameCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
            val sizeCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
            while (c.moveToNext()) {
                val name = c.getString(nameCol) ?: continue
                if (!BackupFiles.isOurs(name)) continue
                out += Entry(
                    uri = android.content.ContentUris.withAppendedId(collection(), c.getLong(idCol)),
                    name = name,
                    size = c.getLong(sizeCol),
                )
            }
        }
        return out
    }

    /** 删除若干备份文件，返回真正删掉的条数。 */
    fun delete(context: Context, uris: List<Uri>): Int =
        uris.count { context.contentResolver.delete(it, null, null) > 0 }

    // ---- 内部 ----

    private fun collection(): Uri =
        MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

    private fun find(context: Context, name: String): Entry? =
        list(context).firstOrNull { it.name == name }

    /**
     * 覆写已有文件。`"wt"` 里的 `t` 是 truncate——不给它，新内容比旧的短时**旧内容的尾巴会留下**，
     * 得到的是一个前半段新、后半段旧的 JSON，而那恰好可能仍是「能解析」的。
     *
     * 失败（多为卸载重装后不再是文件属主）返回 false 让调用方退回新建，不抛。
     */
    private fun overwrite(context: Context, uri: Uri, text: String): Boolean = try {
        context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray()) } != null
    } catch (e: Exception) {
        false
    }

    /**
     * 新建文件。
     *
     * `IS_PENDING` 那一对开关让文件在写完之前对其它应用不可见：几 KB 的写入中途被杀
     * 的概率很低，但代价只有两行，而它挡掉的是「文件管理器里看到一个半截的备份」。
     */
    private fun create(context: Context, name: String, text: String): String {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
            put(MediaStore.MediaColumns.RELATIVE_PATH, BackupFiles.DIR)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = context.contentResolver.insert(collection(), values)
            ?: throw java.io.IOException("建不了备份文件：$name")
        context.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) }
            ?: throw java.io.IOException("写不进备份文件：$name")
        context.contentResolver.update(
            uri,
            ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
            null,
            null,
        )
        // MediaStore 遇到重名会自动改名，真实文件名以它回填的为准，不是我们请求的那个。
        return list(context).firstOrNull { it.uri == uri }?.name ?: name
    }
}
