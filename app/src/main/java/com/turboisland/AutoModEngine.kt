package com.turboisland

import android.content.Context
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class LocalSkinEntry(
    val heroId: Int,
    val skinIdx: Int,
    val skinFullId: Int,
    val skinName: String,
    val skinHash: String
)

data class LocalHeroEntry(
    val heroId: Int,
    val heroName: String,
    val skins: List<LocalSkinEntry>
)

data class LocalCatalogResult(
    val gameVersion: String,
    val heroes: List<LocalHeroEntry>,
    val totalSkins: Int,
    val hasLangMap: Boolean
)

object AutoModEngine {

    private val SOUND_TABLES = listOf(
        "Databin/Client/Sound/HeroSound.bytes",
        "Databin/Client/Sound/LobbySound.bytes",
        "Databin/Client/Sound/BattleBank.bytes",
        "Databin/Client/Sound/LobbyBank.bytes"
    )

    private val SKIN_TO_ROOT_MAP = mapOf(
        "ArtSkinPrefabLOD" to "ArtPrefabLOD",
        "ArtSkinPrefabLODEx" to "ArtPrefabLODEx",
        "ArtSkinLobbyShowLOD" to "ArtLobbyShowLOD",
        "ArtSkinLobbyIdleShowLOD" to "ArtLobbyIdleShowLOD",
        "ArtSkinLobbyShowCamera" to "ArtSkinLobbyShowCamera",
        "CrossFadeTime" to "CrossFadeTime",
        "ignoreActorInfoAnimatorSetting" to "ignoreActorInfoAnimatorSetting",
        "useStateDrivenMecanim" to "useStateDrivenMecanim",
        "bDisableDirLight" to "bDisableDirLight",
        "PreloadAnimatorEffects" to "PreloadAnimatorEffects",
        "ArtSkinLobbyShowMovie" to "ArtSkinLobbyShowMovie",
        "TransConfigs" to "TransConfigs",
        "LookAt" to "LookAt",
        "LightConfig" to "LightConfig",
        "IdleShowConfigs" to "IdleShowConfigs",
        "LobbyScale" to "LobbyScale"
    )

    private val SKIN_ID_REGEX = Regex("(<int\\s+name=\"skinId\"\\s+value=\")(\\d+)(\")")
    private val SKIN_LIST_REGEX = Regex("(<SkinOrAvatarList\\s+id=\")(\\d+)(\")")

    fun scanLocalCatalog(
        ctx: Context,
        onProgress: (String) -> Unit
    ): Result<LocalCatalogResult> = runCatching {
        val ver = ModSkinManager.detectActiveGameVersion(ctx)
            ?: error("Không tìm thấy thư mục Resources/<phiên_bản> của Liên Quân. Hãy kiểm tra Shizuku/SAF và đảm bảo đã mở game ít nhất 1 lần.")

        onProgress("Phát hiện bản $ver • Đang đọc bảng ngôn ngữ...")
        val langMap = loadLanguageMap(ctx, ver)

        onProgress("Đang giải mã heroSkin.bytes ($ver)...")
        val heroSkinRel = "Resources/$ver/Databin/Client/Actor/heroSkin.bytes"
        val hsBytes = ModSkinManager.readGameFileBytes(ctx, heroSkinRel)
            ?: error("Không đọc được $heroSkinRel. Hãy kiểm tra tài nguyên game.")
        val table = MsesTable.parse(hsBytes)
            ?: error("Không giải mã được cấu trúc MSES của heroSkin.bytes (file có thể dùng từ điển nén riêng).")

        val byHero = LinkedHashMap<Int, MutableList<LocalSkinEntry>>()
        val heroNames = HashMap<Int, String>()

        for (rec in table.records) {
            if (rec.size < 24) continue
            val fullId = MsesTable.readIntLE(rec, 0)
            val heroId = MsesTable.readIntLE(rec, 4)
            if (heroId <= 0 || fullId <= 0) continue

            val heroPair = MsesTable.readAsciiStringAt(rec, 8) ?: continue
            val heroHash = heroPair.first
            val skinIdxOff = heroPair.second
            val skinIdx = MsesTable.readIntLE(rec, skinIdxOff)
            val skinPair = MsesTable.readAsciiStringAt(rec, skinIdxOff + 4)
            val skinHash = skinPair?.first.orEmpty()

            if (!heroNames.containsKey(heroId)) {
                val resolvedHero = langMap[heroHash]?.takeIf { it.isNotBlank() }
                    ?: HeroCatalogFallback.nameFor(heroId)
                heroNames[heroId] = resolvedHero
            }

            val resolvedSkin = when {
                skinIdx == 0 -> "Mặc định"
                !langMap[skinHash].isNullOrBlank() -> langMap[skinHash]!!
                else -> "Trang phục #$skinIdx (ID $fullId)"
            }

            val list = byHero.getOrPut(heroId) { mutableListOf() }
            if (list.none { it.skinIdx == skinIdx }) {
                list.add(LocalSkinEntry(heroId, skinIdx, fullId, resolvedSkin, skinHash))
            }
        }

        val heroes = byHero.entries
            .map { (hId, skins) ->
                LocalHeroEntry(
                    heroId = hId,
                    heroName = heroNames[hId] ?: HeroCatalogFallback.nameFor(hId),
                    skins = skins.sortedBy { it.skinIdx }
                )
            }
            .filter { it.skins.size >= 2 }
            .sortedBy { it.heroName.lowercase() }

        val totalSkins = heroes.sumOf { it.skins.count { s -> s.skinIdx > 0 } }
        LocalCatalogResult(ver, heroes, totalSkins, langMap.isNotEmpty())
    }

    fun applyAutoMod(
        ctx: Context,
        hero: LocalHeroEntry,
        targetSkin: LocalSkinEntry,
        sourceSkinIdx: Int,
        onProgress: (String) -> Unit
    ): Result<InstalledModRecord> = runCatching {
        val ver = ModSkinManager.detectActiveGameVersion(ctx)
            ?: error("Không tìm thấy thư mục phiên bản Liên Quân")

        val touchedFiles = mutableListOf<ModFileEntry>()

        // 1. Patch heroSkin.bytes
        onProgress("1/4 • Đang mod bảng heroSkin (${hero.heroName})...")
        val heroSkinRel = "Resources/$ver/Databin/Client/Actor/heroSkin.bytes"
        val hsRaw = ModSkinManager.readOriginalOrCurrent(ctx, heroSkinRel)
            ?: error("Không đọc được $heroSkinRel")
        val hsPatched = patchHeroSkinBytes(hsRaw, hero.heroId, sourceSkinIdx, targetSkin.skinIdx)
            ?: error("Không tìm thấy bản ghi skin #${targetSkin.skinIdx} trong heroSkin.bytes")
        ModSkinManager.backupAndWriteGameFile(ctx, heroSkinRel, hsPatched, touchedFiles)

        // 2. Patch Actor_<heroId>_Infos.pkg.bytes (3D model & lobby show)
        onProgress("2/4 • Đang mod mô hình 3D (Actor_${hero.heroId}_Infos)...")
        val infosRel = "Resources/$ver/Prefab_Characters/Actor_${hero.heroId}_Infos.pkg.bytes"
        val infosRaw = ModSkinManager.readOriginalOrCurrent(ctx, infosRel)
        if (infosRaw != null) {
            val patchedInfos = patchActorInfosZip(infosRaw, sourceSkinIdx, targetSkin.skinIdx)
            if (patchedInfos != null) {
                ModSkinManager.backupAndWriteGameFile(ctx, infosRel, patchedInfos, touchedFiles)
            }
        }

        // 3. Patch Actor_<heroId>_Actions.pkg.bytes (skill visual effects XML)
        onProgress("3/4 • Đang mod hiệu ứng chiêu thức (Actions XML)...")
        val actionsRel = "Resources/$ver/Ages/Prefab_Characters/Prefab_Hero/Actor_${hero.heroId}_Actions.pkg.bytes"
        val actionsRaw = ModSkinManager.readOriginalOrCurrent(ctx, actionsRel)
        if (actionsRaw != null) {
            val patchedActions = patchActorActionsZip(actionsRaw, hero.heroId, sourceSkinIdx, targetSkin.skinIdx)
            if (patchedActions != null) {
                ModSkinManager.backupAndWriteGameFile(ctx, actionsRel, patchedActions, touchedFiles)
            }
        }

        // 4. Patch AssetRef & Sound/Bank tables
        onProgress("4/4 • Đang đồng bộ AssetRef & Âm thanh...")
        val assetRefRel = "Resources/$ver/AssetRefs/Hero/${hero.heroId}_AssetRef.bytes"
        val arRaw = ModSkinManager.readOriginalOrCurrent(ctx, assetRefRel)
        if (arRaw != null) {
            val patchedAr = patchAssetRefBytes(arRaw, hero.heroId, sourceSkinIdx, targetSkin.skinIdx)
            if (patchedAr != null) {
                ModSkinManager.backupAndWriteGameFile(ctx, assetRefRel, patchedAr, touchedFiles)
            }
        }

        for (soundSub in SOUND_TABLES) {
            val rel = "Resources/$ver/$soundSub"
            val sRaw = ModSkinManager.readOriginalOrCurrent(ctx, rel) ?: continue
            val sPatched = patchSoundTableBytes(sRaw, hero.heroId, sourceSkinIdx, targetSkin.skinIdx) ?: continue
            ModSkinManager.backupAndWriteGameFile(ctx, rel, sPatched, touchedFiles)
        }

        val modId = "automod_${hero.heroId}_${targetSkin.skinIdx}_${System.currentTimeMillis()}"
        val scopeLabel = if (sourceSkinIdx < 0) "All→" else "Gốc→"
        val record = InstalledModRecord(
            id = modId,
            hero = hero.heroName,
            name = "$scopeLabel${targetSkin.skinName}",
            source = "AutoMod $ver",
            installedAt = System.currentTimeMillis(),
            files = touchedFiles,
            autoHeroId = hero.heroId,
            autoTargetSkinIdx = targetSkin.skinIdx,
            autoSourceSkinIdx = sourceSkinIdx
        )

        val current = Prefs.getInstalledMods(ctx)
        current.removeAll { it.autoHeroId == hero.heroId && it.autoHeroId > 0 }
        current.add(0, record)
        Prefs.saveInstalledMods(ctx, current)
        record
    }

    fun replayRemainingAutoMods(
        ctx: Context,
        remainingAutoMods: List<InstalledModRecord>,
        onProgress: (String) -> Unit
    ) {
        val ver = ModSkinManager.detectActiveGameVersion(ctx) ?: return
        val dummy = mutableListOf<ModFileEntry>()

        for ((idx, mod) in remainingAutoMods.withIndex()) {
            onProgress("Đồng bộ lại ${mod.hero} (${idx + 1}/${remainingAutoMods.size})...")
            val hId = mod.autoHeroId
            val tSkin = mod.autoTargetSkinIdx
            val sSkin = mod.autoSourceSkinIdx
            if (hId <= 0 || tSkin <= 0) continue

            val hsRel = "Resources/$ver/Databin/Client/Actor/heroSkin.bytes"
            ModSkinManager.readGameFileBytes(ctx, hsRel)?.let { cur ->
                patchHeroSkinBytes(cur, hId, sSkin, tSkin)?.let {
                    ModSkinManager.backupAndWriteGameFile(ctx, hsRel, it, dummy)
                }
            }
            for (soundSub in SOUND_TABLES) {
                val rel = "Resources/$ver/$soundSub"
                ModSkinManager.readGameFileBytes(ctx, rel)?.let { cur ->
                    patchSoundTableBytes(cur, hId, sSkin, tSkin)?.let {
                        ModSkinManager.backupAndWriteGameFile(ctx, rel, it, dummy)
                    }
                }
            }
        }
    }

    // ==================== BINARY PATCHERS ====================

    fun patchHeroSkinBytes(
        rawBytes: ByteArray,
        heroId: Int,
        sourceSkinIdx: Int,
        targetSkinIdx: Int
    ): ByteArray? {
        val table = MsesTable.parse(rawBytes) ?: return null
        val targetFullId = heroId * 100 + targetSkinIdx
        val targetRec = table.records.firstOrNull { rec ->
            rec.size >= 16 && MsesTable.readIntLE(rec, 0) == targetFullId
        } ?: return null

        val targetHeroStr = MsesTable.readAsciiStringAt(targetRec, 8) ?: return null
        val targetSkinIdxOff = targetHeroStr.second

        var modified = false
        for (i in table.records.indices) {
            val rec = table.records[i]
            if (rec.size < 16) continue
            val rHeroId = MsesTable.readIntLE(rec, 4)
            if (rHeroId != heroId) continue
            val rFullId = MsesTable.readIntLE(rec, 0)
            val rHeroStr = MsesTable.readAsciiStringAt(rec, 8) ?: continue
            val rSkinIdx = MsesTable.readIntLE(rec, rHeroStr.second)

            val shouldReplace = if (sourceSkinIdx < 0) true else (rSkinIdx == sourceSkinIdx)
            if (shouldReplace && rSkinIdx != targetSkinIdx) {
                val cloned = targetRec.copyOf()
                MsesTable.writeIntLE(cloned, 0, rFullId)
                MsesTable.writeIntLE(cloned, targetSkinIdxOff, rSkinIdx)
                table.records[i] = cloned
                modified = true
            }
        }
        return if (modified) table.toBytes() else null
    }

    fun patchActorInfosZip(
        rawZipBytes: ByteArray,
        sourceSkinIdx: Int,
        targetSkinIdx: Int
    ): ByteArray? {
        val zipData = AovCodec.decompressIfNeeded(rawZipBytes)
        if (!AovCodec.isPlainZip(zipData)) return null

        val entries = readZipEntries(zipData)
        if (entries.isEmpty()) return null

        var changed = false
        val outEntries = entries.map { (entryName, content) ->
            val root = RootBinaryDom.parse(content)
            if (root == null) {
                entryName to content
            } else {
                val skinPrefab = root.findChild("SkinPrefab")
                val targetIdx = targetSkinIdx - 1
                val targetSkinNode = skinPrefab?.children?.getOrNull(targetIdx)
                if (skinPrefab == null || targetSkinNode == null) {
                    entryName to content
                } else {
                    if (sourceSkinIdx <= 0) {
                        for ((skinField, rootField) in SKIN_TO_ROOT_MAP) {
                            val srcNode = targetSkinNode.findChild(skinField) ?: continue
                            root.replaceOrAddChild(rootField, srcNode.deepCopy(rootField))
                        }
                        changed = true
                    }
                    if (sourceSkinIdx < 0) {
                        for (i in skinPrefab.children.indices) {
                            if (i != targetIdx) {
                                skinPrefab.children[i] = targetSkinNode.deepCopy()
                                changed = true
                            }
                        }
                    } else if (sourceSkinIdx > 0 && sourceSkinIdx - 1 in skinPrefab.children.indices) {
                        skinPrefab.children[sourceSkinIdx - 1] = targetSkinNode.deepCopy()
                        changed = true
                    }
                    entryName to RootBinaryDom.serialize(root)
                }
            }
        }
        return if (changed) writeZipEntries(outEntries) else null
    }

    fun patchActorActionsZip(
        rawZipBytes: ByteArray,
        heroId: Int,
        sourceSkinIdx: Int,
        targetSkinIdx: Int
    ): ByteArray? {
        val zipData = AovCodec.decompressIfNeeded(rawZipBytes)
        if (!AovCodec.isPlainZip(zipData)) return null

        val entries = readZipEntries(zipData)
        if (entries.isEmpty()) return null

        val targetFullId = heroId * 100 + targetSkinIdx
        val targetFullStr = targetFullId.toString()
        val sourceFullStr = (heroId * 100 + sourceSkinIdx.coerceAtLeast(0)).toString()

        var changed = false
        val outEntries = entries.map { (entryName, content) ->
            if (!entryName.endsWith(".xml", ignoreCase = true)) {
                entryName to content
            } else {
                val xml = String(content, Charsets.UTF_8)
                var updated = xml
                if (updated.contains(targetFullStr) || updated.contains("skinId")) {
                    updated = SKIN_ID_REGEX.replace(updated) { m ->
                        val v = m.groupValues[2]
                        when {
                            v == targetFullStr -> "${m.groupValues[1]}$sourceFullStr${m.groupValues[3]}"
                            v == sourceFullStr && sourceSkinIdx >= 0 -> "${m.groupValues[1]}$targetFullStr${m.groupValues[3]}"
                            else -> m.value
                        }
                    }
                    updated = SKIN_LIST_REGEX.replace(updated) { m ->
                        val v = m.groupValues[2]
                        if (v == targetFullStr) "${m.groupValues[1]}$sourceFullStr${m.groupValues[3]}" else m.value
                    }
                }
                if (updated != xml) {
                    changed = true
                    entryName to updated.toByteArray(Charsets.UTF_8)
                } else {
                    entryName to content
                }
            }
        }
        return if (changed) writeZipEntries(outEntries) else null
    }

    fun patchAssetRefBytes(
        rawBytes: ByteArray,
        heroId: Int,
        sourceSkinIdx: Int,
        targetSkinIdx: Int
    ): ByteArray? {
        val root = RootBinaryDom.parse(rawBytes) ?: return null
        val baseSubset = root.findChild("baseSubset") ?: return null
        val skinSubset = root.findChild("skinSubset") ?: return null
        val targetFullStr = (heroId * 100 + targetSkinIdx).toString()

        val targetPair = skinSubset.children.firstOrNull { pair ->
            pair.findChild("v1")?.attrValue("V") == targetFullStr
        } ?: return null

        val targetSub = targetPair.findChild("v2") ?: return null
        var changed = false

        if (sourceSkinIdx <= 0) {
            for (srcList in targetSub.children) {
                val dstList = baseSubset.findChild(srcList.nameStr)
                if (dstList != null) {
                    val existing = dstList.children.mapNotNull { it.attrValue("V") }.toHashSet()
                    for (item in srcList.children) {
                        val v = item.attrValue("V")
                        if (v == null || v !in existing) {
                            dstList.children.add(item.deepCopy())
                            if (v != null) existing.add(v)
                            changed = true
                        }
                    }
                } else {
                    baseSubset.children.add(srcList.deepCopy())
                    changed = true
                }
            }
        }
        return if (changed) RootBinaryDom.serialize(root) else null
    }

    fun patchSoundTableBytes(
        rawBytes: ByteArray,
        heroId: Int,
        sourceSkinIdx: Int,
        targetSkinIdx: Int
    ): ByteArray? {
        val table = MsesTable.parse(rawBytes) ?: return null
        val targetFullId = heroId * 100 + targetSkinIdx
        val targetIds10 = table.records.filter { it.size >= 4 && MsesTable.readIntLE(it, 0) / 10 == targetFullId }
        val targetIds100 = table.records.filter { it.size >= 4 && MsesTable.readIntLE(it, 0) / 100 == targetFullId }
        if (targetIds10.isEmpty() && targetIds100.isEmpty()) return null

        val sourceSkinIndices = if (sourceSkinIdx < 0) (0..25).filter { it != targetSkinIdx } else listOf(sourceSkinIdx)
        val indexById = HashMap<Int, Int>(table.records.size)
        table.records.forEachIndexed { idx, rec ->
            if (rec.size >= 4) indexById[MsesTable.readIntLE(rec, 0)] = idx
        }

        var changed = false
        for (sIdx in sourceSkinIndices) {
            val srcFullId = heroId * 100 + sIdx
            for (tRec in targetIds10) {
                val suffix = MsesTable.readIntLE(tRec, 0) % 10
                val newId = srcFullId * 10 + suffix
                val cloned = tRec.copyOf()
                MsesTable.writeIntLE(cloned, 0, newId)
                val existingPos = indexById[newId]
                if (existingPos != null) {
                    table.records[existingPos] = cloned
                    changed = true
                } else if (sIdx == 0) {
                    indexById[newId] = table.records.size
                    table.records.add(cloned)
                    changed = true
                }
            }
            for (tRec in targetIds100) {
                val suffix = MsesTable.readIntLE(tRec, 0) % 100
                val newId = srcFullId * 100 + suffix
                val cloned = tRec.copyOf()
                MsesTable.writeIntLE(cloned, 0, newId)
                val existingPos = indexById[newId]
                if (existingPos != null) {
                    table.records[existingPos] = cloned
                    changed = true
                } else if (sIdx == 0) {
                    indexById[newId] = table.records.size
                    table.records.add(cloned)
                    changed = true
                }
            }
        }
        return if (changed) table.toBytes() else null
    }

    private fun loadLanguageMap(ctx: Context, ver: String): Map<String, String> {
        val candidates = listOf(
            "Resources/$ver/Languages/VN_Garena_VN/languageMap.txt",
            "Resources/$ver/Languages/VN_Garena_VN/languageMap.bytes",
            "Resources/$ver/Languages/VN/languageMap.txt"
        )
        var raw: ByteArray? = null
        for (rel in candidates) {
            raw = ModSkinManager.readGameFileBytes(ctx, rel)
            if (raw != null && raw.isNotEmpty()) break
        }
        if (raw == null) {
            val found = ModSkinManager.findGameFileByName(ctx, "Resources/$ver/Languages", "languageMap*")
            if (found != null) raw = ModSkinManager.readGameFileBytes(ctx, found)
        }
        if (raw == null) return emptyMap()

        val plain = AovCodec.decompressIfNeeded(raw)
        val text = String(plain, Charsets.UTF_8)
        val map = HashMap<String, String>(4096)
        text.lineSequence().forEach { line ->
            val eq = line.indexOf('=')
            if (eq > 4) {
                val key = line.substring(0, eq).trim()
                val value = line.substring(eq + 1).trim()
                if (key.endsWith("_##") && value.isNotEmpty()) {
                    map[key] = value
                }
            }
        }
        return map
    }

    private fun readZipEntries(zipBytes: ByteArray): List<Pair<String, ByteArray>> {
        val list = mutableListOf<Pair<String, ByteArray>>()
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    list.add(entry.name to zis.readBytes())
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        return list
    }

    private fun writeZipEntries(entries: List<Pair<String, ByteArray>>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            zos.setLevel(0)
            for ((name, data) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(data)
                zos.closeEntry()
            }
        }
        return out.toByteArray()
    }
}
