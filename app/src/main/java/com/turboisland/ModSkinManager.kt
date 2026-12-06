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
    private val VERSION_DIR_REGEX = Regex("^\\d+\\.\\d+(?:\\.\\d+)*$")

    enum class AccessMode {
        ROOT,
        SHIZUKU,
        SAF,
        NONE
    }

    @Volatile
    private var rootCached: Boolean? = null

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

    fun isRootAvailable(forceRecheck: Boolean = false): Boolean {
        if (!forceRecheck && rootCached != null) return rootCached!!
        val ok = runCatching {
            val proc = ProcessBuilder("su", "-c", "id")
                .redirectErrorStream(true)
                .start()
            val out = proc.inputStream.bufferedReader().use { it.readText() }
            val code = proc.waitFor()
            code == 0 && out.contains("uid=0")
        }.getOrDefault(false)
        rootCached = ok
        return ok
    }

    private fun execRootCommand(cmd: String): String {
        return try {
            val proc = ProcessBuilder("su", "-c", cmd)
                .redirectErrorStream(true)
                .start()
            val out = proc.inputStream.bufferedReader().use { it.readText() }.trim()
            val code = proc.waitFor()
            if (code == 0) "OK:$out" else "ERR($code):$out"
        } catch (e: Exception) {
            "ERR:${e.message}"
        }
    }

    private fun execPrivileged(ctx: Context, mode: AccessMode, cmd: String): String {
        return when (mode) {
            AccessMode.ROOT -> execRootCommand(cmd)
            AccessMode.SHIZUKU -> {
                val svc = waitForShizukuService(ctx) ?: return "ERR:Không kết nối được Shizuku"
                svc.execCommand(cmd)
            }
            else -> "ERR:Không có quyền Shell"
        }
    }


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
        runCatching { Shizuku.bindUserService(userServiceArgs, serviceConnection) }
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
        if (isRootAvailable()) return AccessMode.ROOT
        if (hasShizukuPermission(ctx)) {
            ensureShizukuBound(ctx)
            return AccessMode.SHIZUKU
        }
        if (hasValidSaf(ctx)) return AccessMode.SAF
        return AccessMode.NONE
    }

    private fun getStageBaseDir(ctx: Context): File =
        ctx.externalCacheDir ?: ctx.cacheDir

    private fun getOriginalsDir(ctx: Context): File =
        File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "mod_backups/_originals")

    private fun getLegacyBackupDir(ctx: Context, modId: String): File {
        val ext = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "mod_backups/$modId")
        return if (ext.exists()) ext else File(ctx.filesDir, "mod_backups/$modId")
    }

    // ==================== GAME VERSION & DIRECT FILE I/O ====================

    fun detectActiveGameVersion(ctx: Context): String? {
        val mode = detectAccessMode(ctx)
        val candidates = mutableListOf<String>()

        if (mode == AccessMode.ROOT || mode == AccessMode.SHIZUKU) {
            val res = execPrivileged(ctx, mode, "ls -1 ${q("$GAME_FILES_ROOT/Resources")} 2>/dev/null")
            if (res.startsWith("OK:")) {
                res.removePrefix("OK:").lineSequence()
                    .map { it.trim() }
                    .filter { VERSION_DIR_REGEX.matches(it) }
                    .forEach { ver ->
                        val hasHs = execPrivileged(
                            ctx, mode,
                            "[ -f ${q("$GAME_FILES_ROOT/Resources/$ver/Databin/Client/Actor/heroSkin.bytes")} ] && echo Y || echo N"
                        )
                        if (hasHs.startsWith("OK:Y")) candidates.add(ver)
                    }
                if (candidates.isEmpty()) {
                    res.removePrefix("OK:").lineSequence()
                        .map { it.trim() }
                        .filter { VERSION_DIR_REGEX.matches(it) }
                        .forEach { candidates.add(it) }
                }
            }
        } else if (mode == AccessMode.SAF) {
            val filesDir = resolveSafGameFilesDir(ctx) ?: return null
            val resDir = filesDir.findFile("Resources") ?: return null
            resDir.listFiles().filter { it.isDirectory }.forEach { dir ->
                val n = dir.name.orEmpty()
                if (VERSION_DIR_REGEX.matches(n)) candidates.add(n)
            }
        }

        return candidates.maxWithOrNull { a, b -> compareVersions(a, b) }
    }

    fun findGameFileByName(ctx: Context, relDir: String, pattern: String): String? {
        val mode = detectAccessMode(ctx)
        if (mode != AccessMode.ROOT && mode != AccessMode.SHIZUKU) return null
        val fullDir = "$GAME_FILES_ROOT/$relDir"
        val res = execPrivileged(ctx, mode, "find ${q(fullDir)} -maxdepth 3 -iname ${q(pattern)} 2>/dev/null | head -n 1")
        if (!res.startsWith("OK:")) return null
        val found = res.removePrefix("OK:").trim()
        if (found.isEmpty() || !found.startsWith(GAME_FILES_ROOT)) return null
        return found.removePrefix("$GAME_FILES_ROOT/")
    }

    fun readGameFileBytes(ctx: Context, relPath: String): ByteArray? {
        val mode = detectAccessMode(ctx)
        if (mode == AccessMode.ROOT || mode == AccessMode.SHIZUKU) {
            val targetPath = "$GAME_FILES_ROOT/$relPath"
            val tmp = File(getStageBaseDir(ctx), "rd_${UUID.randomUUID()}.bin")
            return try {
                val res = execPrivileged(
                    ctx, mode,
                    "if [ -f ${q(targetPath)} ]; then cp -f ${q(targetPath)} ${q(tmp.absolutePath)} && chmod 666 ${q(tmp.absolutePath)} 2>/dev/null; echo OK; else echo MISS; fi"
                )
                if (res.startsWith("OK:OK") && tmp.exists()) tmp.readBytes() else null
            } finally {
                tmp.delete()
            }
        } else if (mode == AccessMode.SAF) {
            val filesDir = resolveSafGameFilesDir(ctx) ?: return null
            val doc = findSafFile(filesDir, relPath) ?: return null
            return runCatching {
                ctx.contentResolver.openInputStream(doc.uri)?.use { it.readBytes() }
            }.getOrNull()
        }
        return null
    }

    fun readOriginalOrCurrent(ctx: Context, relPath: String): ByteArray? {
        return readGameFileBytes(ctx, relPath)
            ?: File(getOriginalsDir(ctx), relPath).takeIf { it.exists() }?.readBytes()
    }

    fun backupAndWriteGameFile(
        ctx: Context,
        relPath: String,
        newBytes: ByteArray,
        touchedCollector: MutableList<ModFileEntry>
    ) {
        val mode = detectAccessMode(ctx)
        if (mode == AccessMode.NONE) error("Chưa cấp quyền Shizuku hoặc SAF")

        val origFile = File(getOriginalsDir(ctx), relPath)
        val alreadyBackedUp = origFile.exists()

        if (mode == AccessMode.ROOT || mode == AccessMode.SHIZUKU) {
            val targetPath = "$GAME_FILES_ROOT/$relPath"
            val targetParent = targetPath.substringBeforeLast('/')

            val existed = if (alreadyBackedUp) {
                true
            } else {
                val bParent = origFile.parentFile?.absolutePath ?: getOriginalsDir(ctx).absolutePath
                val bRes = execPrivileged(
                    ctx, mode,
                    "if [ -f ${q(targetPath)} ]; then mkdir -p ${q(bParent)} && cp -f ${q(targetPath)} ${q(origFile.absolutePath)} && chmod 666 ${q(origFile.absolutePath)} 2>/dev/null; echo YES; else echo NO; fi"
                )
                if (!bRes.startsWith("OK:")) error("Lỗi backup gốc $relPath: $bRes")
                bRes.removePrefix("OK:").trim() == "YES"
            }

            val tmp = File(getStageBaseDir(ctx), "wr_${UUID.randomUUID()}.bin")
            try {
                tmp.writeBytes(newBytes)
                val cpRes = execPrivileged(
                    ctx, mode,
                    "mkdir -p ${q(targetParent)} && cp -f ${q(tmp.absolutePath)} ${q(targetPath)} && chmod 644 ${q(targetPath)} 2>/dev/null || true"
                )
                if (!cpRes.startsWith("OK:")) error("Lỗi ghi file $relPath: $cpRes")
            } finally {
                tmp.delete()
            }
            if (touchedCollector.none { it.relPath == relPath }) {
                touchedCollector.add(ModFileEntry(relPath, existed))
            }
        } else {
            val safFilesDir = resolveSafGameFilesDir(ctx) ?: error("Không mở được thư mục files qua SAF")
            val existingDoc = findSafFile(safFilesDir, relPath)
            val existed = alreadyBackedUp || (existingDoc != null && existingDoc.exists())

            if (!alreadyBackedUp && existingDoc != null && existingDoc.exists()) {
                origFile.parentFile?.mkdirs()
                ctx.contentResolver.openInputStream(existingDoc.uri)?.use { inp ->
                    FileOutputStream(origFile).use { out -> inp.copyTo(out) }
                } ?: error("Lỗi backup SAF: $relPath")
            }

            val targetDoc = ensureSafFile(safFilesDir, relPath) ?: error("Không tạo được file SAF: $relPath")
            ctx.contentResolver.openOutputStream(targetDoc.uri, "wt")?.use { out ->
                out.write(newBytes)
            } ?: error("Không ghi được file SAF: $relPath")

            if (touchedCollector.none { it.relPath == relPath }) {
                touchedCollector.add(ModFileEntry(relPath, existed))
            }
        }
    }

    // ==================== ONLINE CATALOG & SMART ZIP INSTALLER ====================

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

        val arr = if (body.startsWith("[")) JSONArray(body) else JSONObject(body).getJSONArray("skins")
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
            conn.inputStream.use { input -> FileOutputStream(tempZip).use { out -> input.copyTo(out) } }
            conn.disconnect()

            FileInputStream(tempZip).use { fis ->
                installFromZipStream(ctx, fis, item.hero, item.name, "Online", onProgress).getOrThrow()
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
        val stream = ctx.contentResolver.openInputStream(uri) ?: error("Không thể mở file ZIP đã chọn")
        stream.use { input ->
            installFromZipStream(ctx, input, hero, name, "ZIP máy", onProgress).getOrThrow()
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
        if (mode == AccessMode.NONE) error("Chưa cấp quyền Shizuku hoặc SAF vào thư mục Android/data")

        val activeGameVer = detectActiveGameVersion(ctx)
        val modId = "mod_${System.currentTimeMillis()}"
        val stageDir = File(getStageBaseDir(ctx), "stage_$modId").apply { mkdirs() }

        try {
            onProgress("Đang giải nén gói skin...")
            extractZipSafely(zipStream, stageDir)

            val payloadRoot = resolveFilesPayloadRoot(stageDir)
            val allFiles = payloadRoot.walkTopDown().filter { it.isFile }.toList()
            if (allFiles.isEmpty()) error("File ZIP rỗng hoặc không hợp lệ")

            val entries = mutableListOf<ModFileEntry>()
            var remappedFromVer: String? = null

            allFiles.forEachIndexed { idx, localFile ->
                var relPath = localFile.relativeTo(payloadRoot).invariantSeparatorsPath

                if (relPath.endsWith("/version.txt", ignoreCase = true) || relPath.equals("version.txt", ignoreCase = true)) {
                    return@forEachIndexed
                }

                if (activeGameVer != null && relPath.startsWith("Resources/")) {
                    val parts = relPath.split("/")
                    if (parts.size >= 3 && VERSION_DIR_REGEX.matches(parts[1]) && parts[1] != activeGameVer) {
                        remappedFromVer = parts[1]
                        relPath = "Resources/$activeGameVer/" + parts.drop(2).joinToString("/")
                    }
                }

                if (idx % 4 == 0 || idx == allFiles.lastIndex) {
                    val remapHint = if (remappedFromVer != null) " (khớp bản $activeGameVer)" else ""
                    onProgress("Backup & chép (${idx + 1}/${allFiles.size})$remapHint...")
                }

                backupAndWriteGameFile(ctx, relPath, localFile.readBytes(), entries)
            }

            val finalSource = if (remappedFromVer != null && activeGameVer != null) {
                "$source ($remappedFromVer→$activeGameVer)"
            } else {
                source
            }
            val record = InstalledModRecord(
                id = modId,
                hero = hero.ifBlank { "Liên Quân" },
                name = name.ifBlank { "Mod Skin" },
                source = finalSource,
                installedAt = System.currentTimeMillis(),
                files = entries
            )
            val list = Prefs.getInstalledMods(ctx)
            list.add(0, record)
            Prefs.saveInstalledMods(ctx, list)
            record
        } finally {
            stageDir.deleteRecursively()
        }
    }

    // ==================== UNINSTALL & RESTORE ====================

    fun uninstallMod(
        ctx: Context,
        mod: InstalledModRecord,
        onProgress: (String) -> Unit
    ): Result<Unit> = runCatching {
        val mode = detectAccessMode(ctx)
        if (mode == AccessMode.NONE) error("Cần bật Shizuku hoặc SAF để khôi phục file gốc")

        val allMods = Prefs.getInstalledMods(ctx)
        val remaining = allMods.filterNot { it.id == mod.id }
        val origDir = getOriginalsDir(ctx)
        val legacyDir = getLegacyBackupDir(ctx, mod.id)

        mod.files.forEachIndexed { idx, entry ->
            if (idx % 4 == 0 || idx == mod.files.lastIndex) {
                onProgress("Đang khôi phục (${idx + 1}/${mod.files.size})...")
            }
            val origFile = File(origDir, entry.relPath).takeIf { it.exists() }
                ?: File(legacyDir, entry.relPath).takeIf { it.exists() }
            restoreSingleFile(ctx, mode, entry.relPath, entry.existedBefore, origFile)
        }

        if (legacyDir.exists()) legacyDir.deleteRecursively()
        Prefs.saveInstalledMods(ctx, remaining)

        val remainingAuto = remaining.filter { it.autoHeroId > 0 }
        if (remainingAuto.isNotEmpty()) {
            AutoModEngine.replayRemainingAutoMods(ctx, remainingAuto, onProgress)
        } else if (remaining.isEmpty()) {
            origDir.deleteRecursively()
        }
    }

    fun uninstallAllMods(ctx: Context, onProgress: (String) -> Unit): Result<Unit> = runCatching {
        val mode = detectAccessMode(ctx)
        if (mode == AccessMode.NONE) error("Cần bật Shizuku hoặc SAF để khôi phục file gốc")

        val current = Prefs.getInstalledMods(ctx)
        val origDir = getOriginalsDir(ctx)

        val uniqueEntries = LinkedHashMap<String, ModFileEntry>()
        for (mod in current) {
            for (f in mod.files) {
                val prev = uniqueEntries[f.relPath]
                if (prev == null || (!prev.existedBefore && f.existedBefore)) {
                    uniqueEntries[f.relPath] = f
                }
            }
        }

        val list = uniqueEntries.values.toList()
        list.forEachIndexed { idx, entry ->
            if (idx % 4 == 0 || idx == list.lastIndex) {
                onProgress("Khôi phục gốc (${idx + 1}/${list.size})...")
            }
            val backupFile = File(origDir, entry.relPath).takeIf { it.exists() }
                ?: current.firstNotNullOfOrNull { m -> File(getLegacyBackupDir(ctx, m.id), entry.relPath).takeIf { it.exists() } }
            restoreSingleFile(ctx, mode, entry.relPath, entry.existedBefore, backupFile)
        }

        origDir.deleteRecursively()
        current.forEach { getLegacyBackupDir(ctx, it.id).deleteRecursively() }
        Prefs.saveInstalledMods(ctx, emptyList())
    }

    private fun restoreSingleFile(
        ctx: Context,
        mode: AccessMode,
        relPath: String,
        existedBefore: Boolean,
        backupFile: File?
    ) {
        if (mode == AccessMode.ROOT || mode == AccessMode.SHIZUKU) {
            val targetPath = "$GAME_FILES_ROOT/$relPath"
            if (existedBefore && backupFile != null && backupFile.exists()) {
                val res = execPrivileged(ctx, mode, "cp -f ${q(backupFile.absolutePath)} ${q(targetPath)} && chmod 644 ${q(targetPath)} 2>/dev/null || true")
                if (!res.startsWith("OK:")) error("Lỗi khôi phục file gốc: $res")
            } else if (!existedBefore) {
                execPrivileged(ctx, mode, "rm -f ${q(targetPath)}")
            }
        } else {
            val safFilesDir = resolveSafGameFilesDir(ctx) ?: error("Không truy cập được thư mục files qua SAF")
            if (existedBefore && backupFile != null && backupFile.exists()) {
                val targetDoc = ensureSafFile(safFilesDir, relPath)
                if (targetDoc != null) {
                    ctx.contentResolver.openOutputStream(targetDoc.uri, "wt")?.use { out ->
                        FileInputStream(backupFile).use { inp -> inp.copyTo(out) }
                    }
                }
            } else if (!existedBefore) {
                findSafFile(safFilesDir, relPath)?.delete()
            }
        }
    }

    // ==================== HELPERS ====================

    private fun compareVersions(a: String, b: String): Int {
        val pa = a.split('.').map { it.toIntOrNull() ?: 0 }
        val pb = b.split('.').map { it.toIntOrNull() ?: 0 }
        val max = maxOf(pa.size, pb.size)
        for (i in 0 until max) {
            val diff = (pa.getOrElse(i) { 0 }) - (pb.getOrElse(i) { 0 })
            if (diff != 0) return diff
        }
        return 0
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

    private fun q(s: String): String = "'" + s.replace("'", "'\\''") + "'"
}
