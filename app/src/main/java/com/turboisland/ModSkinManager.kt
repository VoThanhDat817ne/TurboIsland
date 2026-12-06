package com.turboisland

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.net.Uri
import android.os.IBinder
import androidx.documentfile.provider.DocumentFile
import org.json.JSONArray
import org.json.JSONObject
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuProvider
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.zip.ZipInputStream

object ModSkinManager {

    const val AOV_PKG = "com.garena.game.kgvn"
    private const val GAME_FILES_ROOT = "/storage/emulated/0/Android/data/com.garena.game.kgvn/files"

    enum class AccessMode {
        SHIZUKU,
        SAF,
        NONE
    }

    @Volatile
    private var shellService: IModShellService? = null

    private val userServiceArgs = Shizuku.UserServiceArgs(
        ComponentName(BuildConfig.APPLICATION_ID, ShizukuFileService::class.java.name)
    )
        .daemon(false)
        .processNameSuffix("mod_shell")
        .debuggable(BuildConfig.DEBUG)
        .version(BuildConfig.VERSION_CODE)

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            if (binder != null && binder.pingBinder()) {
                shellService = IModShellService.Stub.asInterface(binder)
                IslandBus.onShizukuChanged?.invoke()
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            shellService = null
            IslandBus.onShizukuChanged?.invoke()
        }
    }

    fun isAovInstalled(ctx: Context): Boolean =
        runCatching { ctx.packageManager.getPackageInfo(AOV_PKG, 0) }.isSuccess

    fun refreshShizukuBinder(ctx: Context? = null) {
        if (runCatching { Shizuku.pingBinder() }.getOrDefault(false)) return
        if (ctx != null) {
            runCatching {
                ShizukuProvider.requestBinderForNonProviderProcess(ctx.applicationContext)
            }
        }
    }

    fun isShizukuRunning(ctx: Context? = null): Boolean {
        refreshShizukuBinder(ctx)
        return runCatching { Shizuku.pingBinder() }.getOrDefault(false)
    }

    fun hasShizukuPermission(ctx: Context? = null): Boolean =
        isShizukuRunning(ctx) && runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)

    fun isShellBound(): Boolean = shellService?.asBinder()?.pingBinder() == true

    fun ensureShizukuBound(ctx: Context? = null) {
        if (!hasShizukuPermission(ctx)) return
        if (isShellBound()) return
        runCatching {
            Shizuku.bindUserService(userServiceArgs, serviceConnection)
        }
    }

    fun requestShizukuPermission(ctx: Context, requestCode: Int): Boolean {
        if (!isShizukuRunning(ctx)) return false
        return runCatching {
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                ensureShizukuBound(ctx)
                true
            } else {
                Shizuku.requestPermission(requestCode)
                false
            }
        }.getOrDefault(false)
    }

    fun hasValidSaf(ctx: Context): Boolean {
        val uriStr = Prefs.getSafTreeUri(ctx) ?: return false
        val uri = runCatching { Uri.parse(uriStr) }.getOrNull() ?: return false
        val hasPerm = ctx.contentResolver.persistedUriPermissions.any {
            it.uri == uri && it.isReadPermission && it.isWritePermission
        }
        if (!hasPerm) return false
        val doc = DocumentFile.fromTreeUri(ctx, uri)
        return doc != null && doc.exists() && doc.canWrite()
    }

    fun detectAccessMode(ctx: Context): AccessMode {
        if (hasShizukuPermission(ctx)) {
            ensureShizukuBound(ctx)
            return AccessMode.SHIZUKU
        }
        if (hasValidSaf(ctx)) return AccessMode.SAF
        return AccessMode.NONE
    }

    // Use external app-specific dirs (/storage/emulated/0/Android/data/com.turboisland/...)
    // so BOTH TurboIsland AND Shizuku ADB shell (uid=2000) have full read/write access!
    private fun getStageBaseDir(ctx: Context): File =
        ctx.externalCacheDir ?: ctx.cacheDir

    private fun getBackupBaseDir(ctx: Context): File =
        File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "mod_backups")

    fun fetchOnlineCatalog(urlStr: String): Result<List<OnlineSkinItem>> = runCatching {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10000
            readTimeout = 12000
            requestMethod = "GET"
            setRequestProperty("Accept", "application/json")
        }
        val code = conn.responseCode
        if (code !in 200..299) error("HTTP $code")
        val body = conn.inputStream.bufferedReader().use { it.readText() }.trim()
        conn.disconnect()

        val arr = if (body.startsWith("[")) {
            JSONArray(body)
        } else {
            JSONObject(body).getJSONArray("skins")
        }

        val list = mutableListOf<OnlineSkinItem>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val zipUrl = o.optString("zipUrl", o.optString("url", "")).trim()
            if (zipUrl.isEmpty()) continue
            list.add(
                OnlineSkinItem(
                    id = o.optString("id", "skin_$i"),
                    hero = o.optString("hero", "Tướng LQ"),
                    name = o.optString("name", "Skin Mod ${i + 1}"),
                    version = o.optString("version", "Mới nhất"),
                    size = o.optString("size", "ZIP"),
                    zipUrl = zipUrl
                )
            )
        }
        list
    }

    fun downloadAndInstallSkin(
        ctx: Context,
        item: OnlineSkinItem,
        onProgress: (String) -> Unit
    ): Result<InstalledModRecord> = runCatching {
        onProgress("Đang tải gói ${item.name}...")
        val tempZip = File(getStageBaseDir(ctx), "dl_${UUID.randomUUID()}.zip")
        try {
            val conn = (URL(item.zipUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15000
                readTimeout = 30000
                instanceFollowRedirects = true
            }
            if (conn.responseCode !in 200..299) error("Lỗi tải file (HTTP ${conn.responseCode})")
            conn.inputStream.use { input ->
                FileOutputStream(tempZip).use { out ->
                    input.copyTo(out)
                }
            }
            conn.disconnect()

            FileInputStream(tempZip).use { fis ->
                installFromZipStream(
                    ctx = ctx,
                    zipStream = fis,
                    hero = item.hero,
                    name = item.name,
                    source = "Online",
                    onProgress = onProgress
                ).getOrThrow()
            }
        } finally {
            tempZip.delete()
        }
    }

    fun installFromLocalUri(
        ctx: Context,
        uri: Uri,
        hero: String,
        name: String,
        onProgress: (String) -> Unit
    ): Result<InstalledModRecord> = runCatching {
        val stream = ctx.contentResolver.openInputStream(uri)
            ?: error("Không thể mở file ZIP đã chọn")
        stream.use { input ->
            installFromZipStream(ctx, input, hero, name, "File máy", onProgress).getOrThrow()
        }
    }

    private fun installFromZipStream(
        ctx: Context,
        zipStream: InputStream,
        hero: String,
        name: String,
        source: String,
        onProgress: (String) -> Unit
    ): Result<InstalledModRecord> = runCatching {
        val mode = detectAccessMode(ctx)
        if (mode == AccessMode.NONE) {
            error("Chưa cấp quyền Shizuku hoặc SAF vào thư mục Android/data")
        }

        val modId = "mod_${System.currentTimeMillis()}"
        val stageDir = File(getStageBaseDir(ctx), "stage_$modId").apply { mkdirs() }
        val backupDir = File(getBackupBaseDir(ctx), modId).apply { mkdirs() }

        try {
            onProgress("Đang giải nén gói skin...")
            extractZipSafely(zipStream, stageDir)

            val payloadRoot = resolveFilesPayloadRoot(stageDir)
            val allFiles = payloadRoot.walkTopDown().filter { it.isFile }.toList()
            if (allFiles.isEmpty()) error("File ZIP rỗng hoặc không hợp lệ")

            val alreadyTrackedPaths = Prefs.getInstalledMods(ctx)
                .flatMap { it.files }
                .map { it.relPath }
                .toSet()

            val entries = mutableListOf<ModFileEntry>()

            if (mode == AccessMode.SHIZUKU) {
                val svc = waitForShizukuService(ctx)
                    ?: error("Không kết nối được Shizuku Shell Service. Hãy mở Shizuku kiểm tra.")

                allFiles.forEachIndexed { idx, localFile ->
                    val relPath = localFile.relativeTo(payloadRoot).invariantSeparatorsPath
                    if (idx % 4 == 0 || idx == allFiles.lastIndex) {
                        onProgress("Backup & chép file (${idx + 1}/${allFiles.size})...")
                    }
                    val targetPath = "$GAME_FILES_ROOT/$relPath"
                    val backupFile = File(backupDir, relPath)
                    val targetParent = targetPath.substringBeforeLast('/')

                    val needBackup = relPath !in alreadyTrackedPaths
                    val checkAndBackupCmd = if (needBackup) {
                        val bParent = backupFile.parentFile?.absolutePath ?: backupDir.absolutePath
                        "if [ -f ${q(targetPath)} ]; then mkdir -p ${q(bParent)} && cp -f ${q(targetPath)} ${q(backupFile.absolutePath)} && echo YES; else echo NO; fi"
                    } else {
                        "[ -f ${q(targetPath)} ] && echo YES || echo NO"
                    }
                    val bRes = svc.execCommand(checkAndBackupCmd)
                    if (!bRes.startsWith("OK:")) error("Lỗi backup file gốc: $bRes")
                    val existed = bRes.removePrefix("OK:").trim() == "YES"

                    val cpRes = svc.execCommand(
                        "mkdir -p ${q(targetParent)} && cp -f ${q(localFile.absolutePath)} ${q(targetPath)}"
                    )
                    if (!cpRes.startsWith("OK:")) error("Lỗi chép file mod: $cpRes")

                    entries.add(ModFileEntry(relPath, existed))
                }
            } else {
                val safFilesDir = resolveSafGameFilesDir(ctx)
                    ?: error("Không mở được thư mục files của Liên Quân qua SAF")

                allFiles.forEachIndexed { idx, localFile ->
                    val relPath = localFile.relativeTo(payloadRoot).invariantSeparatorsPath
                    if (idx % 3 == 0 || idx == allFiles.lastIndex) {
                        onProgress("Backup & chép SAF (${idx + 1}/${allFiles.size})...")
                    }
                    val existingDoc = findSafFile(safFilesDir, relPath)
                    val existed = existingDoc != null && existingDoc.exists()

                    if (existed && relPath !in alreadyTrackedPaths) {
                        val backupFile = File(backupDir, relPath).apply { parentFile?.mkdirs() }
                        ctx.contentResolver.openInputStream(existingDoc!!.uri)?.use { inp ->
                            FileOutputStream(backupFile).use { out -> inp.copyTo(out) }
                        } ?: error("Không đọc được file gốc qua SAF: $relPath")
                    }

                    val targetDoc = ensureSafFile(safFilesDir, relPath)
                        ?: error("Không tạo được file trên SAF: $relPath")
                    ctx.contentResolver.openOutputStream(targetDoc.uri, "wt")?.use { out ->
                        FileInputStream(localFile).use { inp -> inp.copyTo(out) }
                    } ?: error("Không ghi được file mod: $relPath")

                    entries.add(ModFileEntry(relPath, existed))
                }
            }

            val record = InstalledModRecord(
                id = modId,
                hero = hero.ifBlank { "Liên Quân" },
                name = name.ifBlank { "Mod Skin" },
                source = source,
                installedAt = System.currentTimeMillis(),
                files = entries
            )
            val list = Prefs.getInstalledMods(ctx)
            list.add(0, record)
            Prefs.saveInstalledMods(ctx, list)
            record
        } catch (t: Throwable) {
            backupDir.deleteRecursively()
            throw t
        } finally {
            stageDir.deleteRecursively()
        }
    }

    fun uninstallMod(
        ctx: Context,
        mod: InstalledModRecord,
        onProgress: (String) -> Unit
    ): Result<Unit> = runCatching {
        val mode = detectAccessMode(ctx)
        if (mode == AccessMode.NONE) {
            error("Cần bật Shizuku hoặc SAF để khôi phục file gốc")
        }

        val extBackupDir = File(getBackupBaseDir(ctx), mod.id)
        val legacyBackupDir = File(ctx.filesDir, "mod_backups/${mod.id}")
        val backupDir = if (extBackupDir.exists()) extBackupDir else legacyBackupDir

        if (mode == AccessMode.SHIZUKU) {
            val svc = waitForShizukuService(ctx) ?: error("Chưa kết nối được Shizuku")
            mod.files.forEachIndexed { idx, entry ->
                if (idx % 4 == 0 || idx == mod.files.lastIndex) {
                    onProgress("Đang khôi phục (${idx + 1}/${mod.files.size})...")
                }
                val targetPath = "$GAME_FILES_ROOT/${entry.relPath}"
                val backupFile = File(backupDir, entry.relPath)
                if (entry.existedBefore && backupFile.exists()) {
                    val res = svc.execCommand("cp -f ${q(backupFile.absolutePath)} ${q(targetPath)}")
                    if (!res.startsWith("OK:")) error("Lỗi khôi phục file gốc: $res")
                } else if (!entry.existedBefore) {
                    svc.execCommand("rm -f ${q(targetPath)}")
                }
            }
        } else {
            val safFilesDir = resolveSafGameFilesDir(ctx)
                ?: error("Không truy cập được thư mục files qua SAF")
            mod.files.forEachIndexed { idx, entry ->
                if (idx % 3 == 0 || idx == mod.files.lastIndex) {
                    onProgress("Khôi phục SAF (${idx + 1}/${mod.files.size})...")
                }
                val backupFile = File(backupDir, entry.relPath)
                if (entry.existedBefore && backupFile.exists()) {
                    val targetDoc = ensureSafFile(safFilesDir, entry.relPath)
                    if (targetDoc != null) {
                        ctx.contentResolver.openOutputStream(targetDoc.uri, "wt")?.use { out ->
                            FileInputStream(backupFile).use { inp -> inp.copyTo(out) }
                        }
                    }
                } else if (!entry.existedBefore) {
                    findSafFile(safFilesDir, entry.relPath)?.delete()
                }
            }
        }

        backupDir.deleteRecursively()
        val remaining = Prefs.getInstalledMods(ctx).filterNot { it.id == mod.id }
        Prefs.saveInstalledMods(ctx, remaining)
    }

    fun uninstallAllMods(ctx: Context, onProgress: (String) -> Unit): Result<Unit> = runCatching {
        val current = Prefs.getInstalledMods(ctx).toList()
        for (mod in current) {
            uninstallMod(ctx, mod, onProgress).getOrThrow()
        }
    }

    private fun extractZipSafely(zipStream: InputStream, destDir: File) {
        val canonicalDest = destDir.canonicalPath + File.separator
        ZipInputStream(zipStream).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val outFile = File(destDir, entry.name)
                if (!outFile.canonicalPath.startsWith(canonicalDest)) {
                    error("File ZIP chứa đường dẫn không hợp lệ")
                }
                if (entry.isDirectory) {
                    outFile.mkdirs()
                } else {
                    outFile.parentFile?.mkdirs()
                    FileOutputStream(outFile).use { fos -> zis.copyTo(fos) }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
    }

    private fun resolveFilesPayloadRoot(stageDir: File): File {
        val filesFolder = stageDir.walkTopDown()
            .maxDepth(6)
            .firstOrNull { it.isDirectory && it.name.equals("files", ignoreCase = true) }
        if (filesFolder != null) return filesFolder

        var cur = stageDir
        val knownGameRoots = setOf("resources", "extra", "sound", "prefabcharacters", "assetbundle", "cdn", "splash")
        while (true) {
            val children = cur.listFiles()?.filter { !it.name.startsWith("__MACOSX") }.orEmpty()
            if (children.size == 1 && children[0].isDirectory) {
                val sub = children[0]
                if (sub.name.lowercase() in knownGameRoots) break
                cur = sub
            } else {
                break
            }
        }
        return cur
    }

    private fun waitForShizukuService(ctx: Context): IModShellService? {
        ensureShizukuBound(ctx)
        repeat(25) {
            val svc = shellService
            if (svc != null && svc.asBinder().pingBinder()) return svc
            Thread.sleep(100)
        }
        return shellService?.takeIf { it.asBinder().pingBinder() }
    }

    private fun resolveSafGameFilesDir(ctx: Context): DocumentFile? {
        val uriStr = Prefs.getSafTreeUri(ctx) ?: return null
        val root = DocumentFile.fromTreeUri(ctx, Uri.parse(uriStr)) ?: return null
        if (!root.exists()) return null
        val name = root.name.orEmpty()
        return when {
            name.equals("files", ignoreCase = true) -> root
            name.equals(AOV_PKG, ignoreCase = true) ->
                root.findFile("files") ?: root.createDirectory("files")
            else -> {
                val pkgDir = root.findFile(AOV_PKG) ?: return null
                pkgDir.findFile("files") ?: pkgDir.createDirectory("files")
            }
        }
    }

    private fun findSafFile(filesDir: DocumentFile, relPath: String): DocumentFile? {
        var cur: DocumentFile? = filesDir
        for (part in relPath.split('/').filter { it.isNotEmpty() }) {
            cur = cur?.findFile(part) ?: return null
        }
        return cur
    }

    private fun ensureSafFile(filesDir: DocumentFile, relPath: String): DocumentFile? {
        val parts = relPath.split('/').filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null
        var cur = filesDir
        for (i in 0 until parts.lastIndex) {
            val dirName = parts[i]
            cur = cur.findFile(dirName) ?: cur.createDirectory(dirName) ?: return null
        }
        val fileName = parts.last()
        return cur.findFile(fileName) ?: cur.createFile("application/octet-stream", fileName)
    }

    private fun q(s: String): String = "'" + s.replace("'", "'\''") + "'"
}
