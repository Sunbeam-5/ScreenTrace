package com.screentrace.app.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.screentrace.app.contract.AppCategory
import com.screentrace.app.contract.DEFAULT_LOW_THRESHOLD_MIN
import com.screentrace.app.data.wallpaper.WallpaperColorScope
import com.screentrace.app.data.wallpaper.WallpaperConfig
import com.screentrace.app.data.wallpaper.WallpaperTuning
import com.screentrace.app.theme.ThemeVariant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

/**
 * §5.8/§6：每日目标、拉取频率、主题/深浅/动态取色、分类修改用 DataStore 持久化。
 * 「分类修改纳入备份与同步」（§4）——categoryOverrides 随备份导出（批 8）。
 * UI 接线在批 6b（AppViewModel 注入）。
 */
class SettingsStore(
    private val dataStore: DataStore<Preferences>,
    /** §5.10 批 C：设备昵称默认值（生产传机型，单测用默认）。 */
    private val defaultDeviceName: String = "本机设备"
) {

    constructor(context: Context) : this(
        context.settingsDataStore,
        android.os.Build.MODEL?.takeIf { it.isNotBlank() } ?: "本机设备"
    )

    val dailyGoalMin: Flow<Int> = dataStore.data.map { it[DAILY_GOAL_MIN] ?: DEFAULT_GOAL_MIN }
    suspend fun setDailyGoalMin(value: Int) = dataStore.edit { it[DAILY_GOAL_MIN] = value }

    /**
     * 拉取频率（§5.8「目标与同步」）。字符串存储保持向后兼容（旧版默认写的是 `daily`），
     * 读取时大小写不敏感匹配枚举名，认不出的一律按默认「每天」。
     */
    val pullFrequency: Flow<PullFrequency> = dataStore.data.map {
        PullFrequency.of(it[PULL_FREQUENCY])
    }
    suspend fun setPullFrequency(value: PullFrequency) =
        dataStore.edit { it[PULL_FREQUENCY] = value.name }

    val themeVariant: Flow<ThemeVariant> = dataStore.data.map {
        runCatching { ThemeVariant.valueOf(it[THEME_VARIANT] ?: "") }
            .getOrDefault(ThemeVariant.MINT)
    }
    suspend fun setThemeVariant(value: ThemeVariant) = dataStore.edit { it[THEME_VARIANT] = value.name }

    val appLanguage: Flow<AppLanguage> = dataStore.data.map { AppLanguage.of(it[APP_LANGUAGE]) }
    suspend fun setAppLanguage(language: AppLanguage) = dataStore.edit {
        it[APP_LANGUAGE] = language.storageKey
    }

    val themeMode: Flow<ThemeMode> = dataStore.data.map { prefs ->
        val raw = prefs[THEME_MODE]
        when {
            raw != null -> runCatching { ThemeMode.valueOf(raw) }.getOrDefault(ThemeMode.SYSTEM)
            DARK_THEME in prefs -> if (prefs[DARK_THEME] == true) ThemeMode.DARK else ThemeMode.LIGHT
            else -> ThemeMode.SYSTEM
        }
    }

    suspend fun setThemeMode(value: ThemeMode) = dataStore.edit {
        it[THEME_MODE] = value.name
        it[DARK_THEME] = (value == ThemeMode.DARK)
    }

    val darkTheme: Flow<Boolean> = dataStore.data.map { it[DARK_THEME] ?: false }
    suspend fun setDarkTheme(value: Boolean) =
        setThemeMode(if (value) ThemeMode.DARK else ThemeMode.LIGHT)

    val dynamicColor: Flow<Boolean> = dataStore.data.map { it[DYNAMIC_COLOR] ?: false }
    suspend fun setDynamicColor(value: Boolean) = dataStore.edit { it[DYNAMIC_COLOR] = value }

    /**
     * §5.4 CR-04 自定义主题种子色（ARGB 长整型）。null = 未启用，走九套预设。
     *
     * 存 Long 而不是 `Color`：DataStore 只认基本类型，且这个值要原样进备份 settings，
     * 存成 Int 会在备份 JSON 里变成负数（ARGB 高位为 1），排查时反而看不懂。
     */
    val customThemeSeed: Flow<Long?> = dataStore.data.map { it[CUSTOM_THEME_SEED] }

    suspend fun setCustomThemeSeed(argb: Long?) = dataStore.edit { prefs ->
        if (argb == null) prefs.remove(CUSTOM_THEME_SEED) else prefs[CUSTOM_THEME_SEED] = argb
    }

    /** 原子切换预设风格：同一次 DataStore edit 同步更新预设、清空自定义种子、关闭动态取色并按需退出壁纸全套主题。 */
    suspend fun applyThemePreset(variant: ThemeVariant, exitWallpaperFullTheme: Boolean) =
        dataStore.edit { prefs ->
            prefs[THEME_VARIANT] = variant.name
            prefs.remove(CUSTOM_THEME_SEED)
            prefs[DYNAMIC_COLOR] = false
            if (exitWallpaperFullTheme) {
                prefs[WALLPAPER_COLOR_SCOPE] = WallpaperColorScope.CARDS_ONLY.name
            }
        }

    /** 原子应用自定义种子色：同一次 DataStore edit 写入种子色并按需退出壁纸全套主题，杜绝中间态回流闪回。 */
    suspend fun applyCustomThemeSeed(argb: Long, exitWallpaperFullTheme: Boolean) =
        dataStore.edit { prefs ->
            prefs[CUSTOM_THEME_SEED] = argb
            if (exitWallpaperFullTheme) {
                prefs[WALLPAPER_COLOR_SCOPE] = WallpaperColorScope.CARDS_ONLY.name
            }
        }

    /**
     * 「低于 x 小时算少」的阈值（分钟）。日历页那张卡片的标题与计数都取自这里，
     * 不再写死 2 小时——作息不同的人对这个线的感受完全不同。
     */
    val lowUsageThresholdMin: Flow<Int> = dataStore.data.map {
        LowUsageThreshold.clampMinutes(
            it[LOW_USAGE_THRESHOLD_MIN] ?: DEFAULT_LOW_THRESHOLD_MIN
        )
    }

    suspend fun setLowUsageThresholdMin(value: Int) =
        dataStore.edit { it[LOW_USAGE_THRESHOLD_MIN] = LowUsageThreshold.clampMinutes(value) }

    /**
     * §5.8 首启向导是否已完成（含「跳过」）。
     *
     * 只用于决定要不要盖向导，**不参与备份导出**：换机恢复备份后仍然应该看一次
     * 本机的授权状态，而不是被备份里的 true 直接跳过。
     */
    val onboardingDone: Flow<Boolean> = dataStore.data.map { it[ONBOARDING_DONE] ?: false }

    suspend fun setOnboardingDone(value: Boolean) =
        dataStore.edit { it[ONBOARDING_DONE] = value }

    /** 分类覆盖（§4：用户可改并纳入备份）：`pkg=CATEGORY` 编码。 */
    val categoryOverrides: Flow<Map<String, AppCategory>> = dataStore.data.map { prefs ->
        (prefs[CATEGORY_OVERRIDES] ?: emptySet()).mapNotNull { encoded ->
            val idx = encoded.indexOf('=')
            if (idx <= 0) return@mapNotNull null
            val pkg = encoded.substring(0, idx)
            val category = runCatching { AppCategory.valueOf(encoded.substring(idx + 1)) }.getOrNull()
            category?.let { pkg to it }
        }.toMap()
    }

    /** 恢复备份时整批写入（§5.10「同时恢复设置」勾选后）。 */
    suspend fun setCategoryOverrides(overrides: Map<String, AppCategory>) = dataStore.edit { prefs ->
        prefs[CATEGORY_OVERRIDES] = overrides.map { (pkg, category) -> "$pkg=${category.name}" }.toSet()
    }

    suspend fun setCategoryOverride(pkg: String, category: AppCategory) = dataStore.edit { prefs ->
        val current = prefs[CATEGORY_OVERRIDES] ?: emptySet()
        prefs[CATEGORY_OVERRIDES] = current.filterNot { it.startsWith("$pkg=") }.toSet() + "$pkg=${category.name}"
        // 切回内置分类时清除该包的自定义分类映射
        val custom = prefs[CUSTOM_CATEGORY_OVERRIDES] ?: emptySet()
        prefs[CUSTOM_CATEGORY_OVERRIDES] = custom.filterNot { it.startsWith("$pkg=") }.toSet()
    }

    // ---- v1.1.0：自定义应用分类（DataStore 叠加层，零 Room Schema 迁移）----

    val customCategories: Flow<List<String>> = dataStore.data.map { prefs ->
        decodeCustomCategories(prefs[CUSTOM_CATEGORIES])
    }

    val customCategoryOverrides: Flow<Map<String, String>> = dataStore.data.map { prefs ->
        decodeCustomOverrides(prefs[CUSTOM_CATEGORY_OVERRIDES])
    }

    /** 新增自定义分类；成功返回 null，校验不通过返回提示文案。 */
    suspend fun addCustomCategory(rawName: String): String? {
        var error: String? = null
        dataStore.edit { prefs ->
            val current = decodeCustomCategories(prefs[CUSTOM_CATEGORIES])
            val clean = CustomCategoryRules.normalize(rawName)
            val err = CustomCategoryRules.validate(clean, current)
            if (err != null) {
                error = err
                return@edit
            }
            prefs[CUSTOM_CATEGORIES] = encodeCustomCategories(current + clean)
        }
        return error
    }

    /** 原子重命名自定义分类，并同步更新所有指向旧名称的包名覆盖。 */
    suspend fun renameCustomCategory(oldName: String, rawNewName: String): String? {
        var error: String? = null
        dataStore.edit { prefs ->
            val current = decodeCustomCategories(prefs[CUSTOM_CATEGORIES])
            if (oldName !in current) {
                error = "未找到该分类"
                return@edit
            }
            val clean = CustomCategoryRules.normalize(rawNewName)
            if (clean == oldName) return@edit
            val err = CustomCategoryRules.validate(clean, current, ignoreName = oldName)
            if (err != null) {
                error = err
                return@edit
            }
            prefs[CUSTOM_CATEGORIES] = encodeCustomCategories(
                current.map { if (it == oldName) clean else it }
            )
            val overrides = decodeCustomOverrides(prefs[CUSTOM_CATEGORY_OVERRIDES])
                .mapValues { (_, cat) -> if (cat == oldName) clean else cat }
            prefs[CUSTOM_CATEGORY_OVERRIDES] = encodeCustomOverrides(overrides)
        }
        return error
    }

    /** 删除自定义分类并清理指向它的映射（受影响应用自动回落内置分类）。 */
    suspend fun deleteCustomCategory(name: String) = dataStore.edit { prefs ->
        val next = decodeCustomCategories(prefs[CUSTOM_CATEGORIES]).filterNot { it == name }
        prefs[CUSTOM_CATEGORIES] = encodeCustomCategories(next)
        val overrides = decodeCustomOverrides(prefs[CUSTOM_CATEGORY_OVERRIDES])
            .filterValues { it != name }
        prefs[CUSTOM_CATEGORY_OVERRIDES] = encodeCustomOverrides(overrides)
    }

    /** 为指定包名设置（或清除）自定义分类覆盖。 */
    suspend fun setCustomCategoryOverride(pkg: String, customName: String?) = dataStore.edit { prefs ->
        val cleanPkg = pkg.trim()
        if (cleanPkg.isEmpty()) return@edit
        val overrides = decodeCustomOverrides(prefs[CUSTOM_CATEGORY_OVERRIDES]).toMutableMap()
        if (customName == null) {
            overrides.remove(cleanPkg)
        } else {
            val validCategories = decodeCustomCategories(prefs[CUSTOM_CATEGORIES])
            if (customName in validCategories) {
                overrides[cleanPkg] = customName
            }
        }
        prefs[CUSTOM_CATEGORY_OVERRIDES] = encodeCustomOverrides(overrides)
    }

    /** 备份恢复整批写入自定义分类与覆盖（仅保留有效分类与映射）。 */
    suspend fun setCustomCategoriesAndOverrides(
        categories: List<String>,
        overrides: Map<String, String>
    ) = dataStore.edit { prefs ->
        val sanitized = mutableListOf<String>()
        categories.forEach { raw ->
            val clean = CustomCategoryRules.normalize(raw)
            if (CustomCategoryRules.validate(clean, sanitized) == null) {
                sanitized += clean
            }
        }
        val validSet = sanitized.toSet()
        val validOverrides = overrides
            .mapKeys { it.key.trim() }
            .filterKeys { it.isNotEmpty() }
            .filterValues { it in validSet }
        prefs[CUSTOM_CATEGORIES] = encodeCustomCategories(sanitized)
        prefs[CUSTOM_CATEGORY_OVERRIDES] = encodeCustomOverrides(validOverrides)
    }

    private fun decodeCustomCategories(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            kotlinx.serialization.json.Json.decodeFromString(
                kotlinx.serialization.builtins.ListSerializer(
                    kotlinx.serialization.serializer<String>()
                ),
                raw
            )
        }.getOrDefault(emptyList())
    }

    private fun encodeCustomCategories(list: List<String>): String =
        kotlinx.serialization.json.Json.encodeToString(
            kotlinx.serialization.builtins.ListSerializer(
                kotlinx.serialization.serializer<String>()
            ),
            list
        )

    private fun decodeCustomOverrides(raw: Set<String>?): Map<String, String> =
        (raw ?: emptySet()).mapNotNull { encoded ->
            val idx = encoded.indexOf('=')
            if (idx <= 0) return@mapNotNull null
            val pkg = encoded.substring(0, idx)
            val name = encoded.substring(idx + 1)
            if (name.isBlank()) null else pkg to name
        }.toMap()

    private fun encodeCustomOverrides(map: Map<String, String>): Set<String> =
        map.entries.map { (pkg, name) -> "$pkg=$name" }.toSet()

    /**
     * 批 14d（2A）：统计排除包名集合（仅影响应用构成/排行展示，不删改底层原始入库数据，
     * 也不扣减设备级物理亮屏总时长）。随备份 `BackupSettings.excludedPackages` 导出恢复。
     */
    val excludedPackages: Flow<Set<String>> = dataStore.data.map { prefs ->
        (prefs[EXCLUDED_PACKAGES] ?: emptySet())
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()
    }

    suspend fun setExcludedPackages(pkgs: Set<String>) = dataStore.edit { prefs ->
        prefs[EXCLUDED_PACKAGES] = pkgs.asSequence().map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    }

    suspend fun setPackageExcluded(pkg: String, excluded: Boolean) = dataStore.edit { prefs ->
        val clean = pkg.trim()
        if (clean.isEmpty()) return@edit
        val current = prefs[EXCLUDED_PACKAGES] ?: emptySet()
        prefs[EXCLUDED_PACKAGES] = if (excluded) current + clean else current - clean
    }

    // ---- CR-15 ③ 批 C：本机设备身份（§5.10；只存 DataStore，不进 Room / 备份 settings）----

    /**
     * 首启生成一次 UUID v4，之后永远复用；卸载重装才会变。
     * 用 `edit` 内的二次检查保证并发调用只有一个 ID 胜出。
     */
    suspend fun getOrCreateDeviceId(): String {
        dataStore.data.first()[DEVICE_ID]?.let { return it }
        val generated = java.util.UUID.randomUUID().toString()
        dataStore.edit { prefs ->
            if (prefs[DEVICE_ID] == null) prefs[DEVICE_ID] = generated
        }
        return dataStore.data.first()[DEVICE_ID] ?: generated
    }

    /** 昵称只给人看，可改；空串则回落到机型默认值。 */
    val deviceNickname: Flow<String> = dataStore.data.map {
        it[DEVICE_NICKNAME]?.trim()?.takeIf { value -> value.isNotEmpty() } ?: defaultDeviceName
    }

    suspend fun setDeviceNickname(value: String) = dataStore.edit { prefs ->
        val clean = value.trim().take(32)
        if (clean.isEmpty()) prefs.remove(DEVICE_NICKNAME) else prefs[DEVICE_NICKNAME] = clean
    }

    /** 导出 JSON 顶层 `device` 的来源；恢复流程**不得**把这个 id 写回本机。 */
    suspend fun currentDevice(): DeviceInfo = DeviceInfo(
        id = getOrCreateDeviceId(),
        nickname = deviceNickname.first(),
        model = defaultDeviceName
    )

    // ---- CR-21 ③：当前查看哪台设备（指针）----

    /**
     * 当前正在查看哪台设备的数据。空串 = 本机（尚未切换过）。
     *
     * 只存 DataStore、不进备份 JSON——它描述的是「本机现在在看谁的库」，
     * 跟着备份走会让换机后的新机莫名其妙地停在别人的数据上。
     */
    val currentDeviceId: Flow<String> = dataStore.data.map { it[CURRENT_DEVICE_ID] ?: "" }

    suspend fun setCurrentDeviceId(value: String) = dataStore.edit { prefs ->
        prefs[CURRENT_DEVICE_ID] = value.trim()
    }

    // ---- CR-21 ②：跨设备合并的防重复记账 ----

    /**
     * 「来源设备 ID → 已合并的日期集合」。
     *
     * 累加口径下重复导入同一天会翻倍，所以必须记账：合并过一次的日子不再并入。
     * 编码成**多条** `"<deviceId>|<date>"` 字符串存进 DataStore（**不进备份 JSON**），
     * 同一设备的多个日期各占一条；解码时同键**取并集**（见 [decodeLedger]）。
     */
    val mergeLedger: Flow<Map<String, Set<String>>> = dataStore.data.map { prefs ->
        decodeLedger(prefs[MERGE_LEDGER])
    }

    /** 某台来源设备已合并过的日期（空集合 = 还没合过）。 */
    suspend fun mergedDatesOf(deviceId: String): Set<String> =
        decodeLedger(dataStore.data.first()[MERGE_LEDGER])[deviceId].orEmpty()

    /** 合并成功后记账；已记过的日期不会丢。 */
    suspend fun recordMergedDates(deviceId: String, dates: Set<String>) {
        if (dates.isEmpty()) return
        dataStore.edit { prefs ->
            val current = decodeLedger(prefs[MERGE_LEDGER])
            val merged = current[deviceId].orEmpty() + dates
            val next = current.toMutableMap()
            next[deviceId] = merged
            prefs[MERGE_LEDGER] = encodeLedger(next)
        }
    }

    /**
     * 解码记账条目。
     *
     * CR-21 补记：**同键必须取并集**。记账编码成多条「来源设备 ID|日期」条目，
     * 早期实现用 `.toMap()` 收尾——同键条目互相**覆盖**，只剩最后一个日期，
     * 于是第二次合并时其余已合并日期被当成「新日期」再并一遍，当天数据翻倍
     * （Redmi 真机实测：11-10 由 1530 分钟变 2295 分钟）。
     */
    private fun decodeLedger(raw: Set<String>?): Map<String, Set<String>> {
        val out = mutableMapOf<String, MutableSet<String>>()
        (raw ?: emptySet()).forEach { entry ->
            val idx = entry.indexOf('|')
            if (idx <= 0) return@forEach
            val id = entry.substring(0, idx)
            // 兼容早期可能出现的「同一条目内逗号分隔多个日期」写法
            entry.substring(idx + 1)
                .split(',')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .forEach { date ->
                    out.getOrPut(id) { mutableSetOf() }.add(date)
                }
        }
        return out
    }

    private fun encodeLedger(ledger: Map<String, Set<String>>): Set<String> =
        ledger.entries.flatMap { (id, dates) -> dates.map { "$id|$it" } }.toSet()

    // ---- CR-15 ⑤ 批 E：自定义壁纸参数（§5.4；不进 BackupSettings / JSON 备份）----

    val wallpaper: Flow<WallpaperConfig> = dataStore.data.map { prefs ->
        WallpaperConfig(
            enabled = prefs[WALLPAPER_ENABLED] ?: false,
            dimPercent = WallpaperTuning.clampDim(
                prefs[WALLPAPER_DIM] ?: WallpaperConfig.DEFAULT_DIM
            ),
            blurDp = WallpaperTuning.clampBlur(prefs[WALLPAPER_BLUR] ?: 0),
            brightness = WallpaperTuning.clampBrightness(prefs[WALLPAPER_BRIGHTNESS] ?: 128),
            cropScale = WallpaperTuning.clampCropScale(prefs[WALLPAPER_CROP_SCALE] ?: 1f),
            cropOffsetX = WallpaperTuning.clampCropOffset(prefs[WALLPAPER_CROP_TX] ?: 0f),
            cropOffsetY = WallpaperTuning.clampCropOffset(prefs[WALLPAPER_CROP_TY] ?: 0f),
            // CR-20 ②：壁纸主色与配色范围（都不进备份）
            seedColor = prefs[WALLPAPER_SEED] ?: 0,
            colorScope = wallpaperScope(prefs[WALLPAPER_COLOR_SCOPE])
        )
    }

    /** 配色范围的持久化字符串 → 枚举；不认识的值回落「仅卡片」。 */
    private fun wallpaperScope(raw: String?): WallpaperColorScope =
        WallpaperColorScope.values().firstOrNull { it.name == raw } ?: WallpaperColorScope.CARDS_ONLY

    suspend fun setWallpaper(config: WallpaperConfig) = dataStore.edit { prefs ->
        prefs[WALLPAPER_ENABLED] = config.enabled
        prefs[WALLPAPER_DIM] = WallpaperTuning.clampDim(config.dimPercent)
        prefs[WALLPAPER_BLUR] = WallpaperTuning.clampBlur(config.blurDp)
        prefs[WALLPAPER_BRIGHTNESS] = WallpaperTuning.clampBrightness(config.brightness)
        prefs[WALLPAPER_CROP_SCALE] = WallpaperTuning.clampCropScale(config.cropScale)
        prefs[WALLPAPER_CROP_TX] = WallpaperTuning.clampCropOffset(config.cropOffsetX)
        prefs[WALLPAPER_CROP_TY] = WallpaperTuning.clampCropOffset(config.cropOffsetY)
        // CR-20 ②
        prefs[WALLPAPER_SEED] = config.seedColor
        prefs[WALLPAPER_COLOR_SCOPE] = config.colorScope.name
    }

    /** 恢复默认：清参数；图片文件由 WallpaperStore.clear() 单独删。 */
    suspend fun clearWallpaper() = dataStore.edit { prefs ->
        prefs.remove(WALLPAPER_ENABLED)
        prefs.remove(WALLPAPER_DIM)
        prefs.remove(WALLPAPER_BLUR)
        prefs.remove(WALLPAPER_BRIGHTNESS)
        prefs.remove(WALLPAPER_CROP_SCALE)
        prefs.remove(WALLPAPER_CROP_TX)
        prefs.remove(WALLPAPER_CROP_TY)
        // CR-20 ②
        prefs.remove(WALLPAPER_SEED)
        prefs.remove(WALLPAPER_COLOR_SCOPE)
    }

    // ---- 批 8b：云同步非机密配置与状态（§5.10；密码/令牌在 SyncCredentials）----

    /** WebDAV 地址（默认坚果云，可改任意 WebDAV 服务）。 */
    val webdavUrl: Flow<String> = dataStore.data.map { it[WEBDAV_URL] ?: com.screentrace.app.data.sync.WebDavProvider.JIANGUOYUN_URL }
    suspend fun setWebdavUrl(value: String) = dataStore.edit { it[WEBDAV_URL] = value }

    val webdavUsername: Flow<String> = dataStore.data.map { it[WEBDAV_USERNAME] ?: "" }
    suspend fun setWebdavUsername(value: String) = dataStore.edit { it[WEBDAV_USERNAME] = value }

    /** 远端目录（默认 /screen-time/）。 */
    val webdavRemoteDir: Flow<String> = dataStore.data.map { it[WEBDAV_REMOTE_DIR] ?: "/screen-time/" }
    suspend fun setWebdavRemoteDir(value: String) = dataStore.edit { it[WEBDAV_REMOTE_DIR] = value }

    /** 批 8b-2：Google Drive 用户配置的 GCP Android OAuth Client ID（非机密，不进备份 JSON）。 */
    val googleDriveClientId: Flow<String> = dataStore.data.map { it[GDRIVE_CLIENT_ID] ?: "" }
    suspend fun setGoogleDriveClientId(value: String) = dataStore.edit { it[GDRIVE_CLIENT_ID] = value.trim() }

    /** 批 8b-2：已授权的 Google 账号邮箱展示用（退出登录清除，不进备份 JSON）。 */
    val googleDriveAccountEmail: Flow<String> = dataStore.data.map { it[GDRIVE_ACCOUNT_EMAIL] ?: "" }
    suspend fun setGoogleDriveAccountEmail(value: String) = dataStore.edit {
        val clean = value.trim()
        if (clean.isEmpty()) it.remove(GDRIVE_ACCOUNT_EMAIL) else it[GDRIVE_ACCOUNT_EMAIL] = clean
    }

    /** Phase 4 / P1-1：按同步后端隔离的自动同步频率（默认关闭，§5.10）。 */
    fun syncFrequency(backend: com.screentrace.app.data.sync.SyncBackend): Flow<SyncFrequency> =
        dataStore.data.map { SyncFrequency.of(it[syncFrequencyKey(backend)]) }

    suspend fun setSyncFrequency(
        backend: com.screentrace.app.data.sync.SyncBackend,
        value: SyncFrequency
    ) = dataStore.edit { it[syncFrequencyKey(backend)] = value.name }

    /** Phase 4 / P1-1：按同步后端隔离的仅 Wi-Fi 开关（默认开启，§5.10）。 */
    fun syncWifiOnly(backend: com.screentrace.app.data.sync.SyncBackend): Flow<Boolean> =
        dataStore.data.map { it[syncWifiOnlyKey(backend)] ?: true }

    suspend fun setSyncWifiOnly(
        backend: com.screentrace.app.data.sync.SyncBackend,
        value: Boolean
    ) = dataStore.edit { it[syncWifiOnlyKey(backend)] = value }

    /** Phase 4 / P1-1：按同步后端隔离的上次同步时间与结果（失败静默写状态，§5.10）。 */
    fun syncLastAt(backend: com.screentrace.app.data.sync.SyncBackend): Flow<Long?> =
        dataStore.data.map { it[syncLastAtKey(backend)] }

    fun syncLastOk(backend: com.screentrace.app.data.sync.SyncBackend): Flow<Boolean?> =
        dataStore.data.map { it[syncLastOkKey(backend)] }

    fun syncLastMessage(backend: com.screentrace.app.data.sync.SyncBackend): Flow<String> =
        dataStore.data.map { it[syncLastMessageKey(backend)] ?: "" }

    suspend fun recordSync(
        backend: com.screentrace.app.data.sync.SyncBackend,
        atMs: Long,
        ok: Boolean,
        message: String
    ) = dataStore.edit {
        it[syncLastAtKey(backend)] = atMs
        it[syncLastOkKey(backend)] = ok
        it[syncLastMessageKey(backend)] = message
    }

    /** 自动同步频率（默认关闭，§5.10；WebDAV 兼容入口）。 */
    val syncFrequency: Flow<SyncFrequency> = syncFrequency(com.screentrace.app.data.sync.SyncBackend.WEBDAV)
    suspend fun setSyncFrequency(value: SyncFrequency) =
        setSyncFrequency(com.screentrace.app.data.sync.SyncBackend.WEBDAV, value)

    /** 仅 Wi-Fi 同步（默认开启，§5.10；WebDAV 兼容入口）。 */
    val syncWifiOnly: Flow<Boolean> = syncWifiOnly(com.screentrace.app.data.sync.SyncBackend.WEBDAV)
    suspend fun setSyncWifiOnly(value: Boolean) =
        setSyncWifiOnly(com.screentrace.app.data.sync.SyncBackend.WEBDAV, value)

    /** 上次同步时间与结果（失败静默写状态，设置页展示，§5.10；WebDAV 兼容入口）。 */
    val syncLastAt: Flow<Long?> = syncLastAt(com.screentrace.app.data.sync.SyncBackend.WEBDAV)
    val syncLastOk: Flow<Boolean?> = syncLastOk(com.screentrace.app.data.sync.SyncBackend.WEBDAV)
    val syncLastMessage: Flow<String> = syncLastMessage(com.screentrace.app.data.sync.SyncBackend.WEBDAV)
    suspend fun recordSync(atMs: Long, ok: Boolean, message: String) =
        recordSync(com.screentrace.app.data.sync.SyncBackend.WEBDAV, atMs, ok, message)

    private fun syncFrequencyKey(backend: com.screentrace.app.data.sync.SyncBackend) = when (backend) {
        com.screentrace.app.data.sync.SyncBackend.WEBDAV -> SYNC_FREQUENCY
        com.screentrace.app.data.sync.SyncBackend.GOOGLE_DRIVE -> GDRIVE_SYNC_FREQUENCY
    }

    private fun syncWifiOnlyKey(backend: com.screentrace.app.data.sync.SyncBackend) = when (backend) {
        com.screentrace.app.data.sync.SyncBackend.WEBDAV -> SYNC_WIFI_ONLY
        com.screentrace.app.data.sync.SyncBackend.GOOGLE_DRIVE -> GDRIVE_SYNC_WIFI_ONLY
    }

    private fun syncLastAtKey(backend: com.screentrace.app.data.sync.SyncBackend) = when (backend) {
        com.screentrace.app.data.sync.SyncBackend.WEBDAV -> SYNC_LAST_AT
        com.screentrace.app.data.sync.SyncBackend.GOOGLE_DRIVE -> GDRIVE_SYNC_LAST_AT
    }

    private fun syncLastOkKey(backend: com.screentrace.app.data.sync.SyncBackend) = when (backend) {
        com.screentrace.app.data.sync.SyncBackend.WEBDAV -> SYNC_LAST_OK
        com.screentrace.app.data.sync.SyncBackend.GOOGLE_DRIVE -> GDRIVE_SYNC_LAST_OK
    }

    private fun syncLastMessageKey(backend: com.screentrace.app.data.sync.SyncBackend) = when (backend) {
        com.screentrace.app.data.sync.SyncBackend.WEBDAV -> SYNC_LAST_MESSAGE
        com.screentrace.app.data.sync.SyncBackend.GOOGLE_DRIVE -> GDRIVE_SYNC_LAST_MESSAGE
    }

    // ---- CR-30 §7-30：周期总结提醒（每周一 / 每月 1 日 20:00，默认全部关闭）----

    val weeklyReminderEnabled: Flow<Boolean> = dataStore.data.map { it[WEEKLY_REMINDER_ENABLED] ?: false }
    suspend fun setWeeklyReminderEnabled(enabled: Boolean) = dataStore.edit {
        it[WEEKLY_REMINDER_ENABLED] = enabled
    }

    val monthlyReminderEnabled: Flow<Boolean> = dataStore.data.map { it[MONTHLY_REMINDER_ENABLED] ?: false }
    suspend fun setMonthlyReminderEnabled(enabled: Boolean) = dataStore.edit {
        it[MONTHLY_REMINDER_ENABLED] = enabled
    }

    val reminderHour: Flow<Int> = dataStore.data.map {
        (it[REMINDER_HOUR] ?: com.screentrace.app.data.reminder.ReminderConfig.DEFAULT_HOUR).coerceIn(0, 23)
    }
    suspend fun setReminderHour(hour: Int) = dataStore.edit {
        it[REMINDER_HOUR] = hour.coerceIn(0, 23)
    }

    /** v1.1.0：周期总结提醒分钟（0..59，默认 0）。 */
    val reminderMinute: Flow<Int> = dataStore.data.map {
        (it[REMINDER_MINUTE] ?: com.screentrace.app.data.reminder.ReminderConfig.DEFAULT_MINUTE).coerceIn(0, 59)
    }
    suspend fun setReminderTime(hour: Int, minute: Int) = dataStore.edit {
        it[REMINDER_HOUR] = hour.coerceIn(0, 23)
        it[REMINDER_MINUTE] = minute.coerceIn(0, 59)
    }

    val lastWeeklyReminderKey: Flow<String?> = dataStore.data.map { it[LAST_WEEKLY_REMINDER_KEY] }
    suspend fun setLastWeeklyReminderKey(key: String) = dataStore.edit {
        it[LAST_WEEKLY_REMINDER_KEY] = key
    }

    val lastMonthlyReminderKey: Flow<String?> = dataStore.data.map { it[LAST_MONTHLY_REMINDER_KEY] }
    suspend fun setLastMonthlyReminderKey(key: String) = dataStore.edit {
        it[LAST_MONTHLY_REMINDER_KEY] = key
    }

    /** 一次性读取当前持久化的周期总结提醒配置（单一真源）。 */
    suspend fun readReminderConfig(): com.screentrace.app.data.reminder.ReminderConfig {
        val prefs = dataStore.data.first()
        return com.screentrace.app.data.reminder.ReminderConfig(
            weeklyEnabled = prefs[WEEKLY_REMINDER_ENABLED] ?: false,
            monthlyEnabled = prefs[MONTHLY_REMINDER_ENABLED] ?: false,
            hour = (prefs[REMINDER_HOUR] ?: com.screentrace.app.data.reminder.ReminderConfig.DEFAULT_HOUR).coerceIn(0, 23),
            minute = (prefs[REMINDER_MINUTE] ?: com.screentrace.app.data.reminder.ReminderConfig.DEFAULT_MINUTE).coerceIn(0, 59)
        )
    }

    /**
     * 原子写入全部周期总结提醒配置（单次 `dataStore.edit`）。
     * 可选同时预置当前已到期周期的去重键，避免用户周四新开开关后次日冷启动突兀补发旧周期。
     */
    suspend fun setReminderConfig(
        weeklyEnabled: Boolean,
        monthlyEnabled: Boolean,
        hour: Int,
        minute: Int,
        seedLastWeeklyKey: String? = null,
        seedLastMonthlyKey: String? = null
    ) = dataStore.edit {
        it[WEEKLY_REMINDER_ENABLED] = weeklyEnabled
        it[MONTHLY_REMINDER_ENABLED] = monthlyEnabled
        it[REMINDER_HOUR] = hour.coerceIn(0, 23)
        it[REMINDER_MINUTE] = minute.coerceIn(0, 59)
        if (seedLastWeeklyKey != null) it[LAST_WEEKLY_REMINDER_KEY] = seedLastWeeklyKey
        if (seedLastMonthlyKey != null) it[LAST_MONTHLY_REMINDER_KEY] = seedLastMonthlyKey
    }

    /**
     * 批 14e（3A）：Shizuku 掉线 / 重启主动提醒开关（默认关闭；不进备份，因不同手机是否安装 Shizuku 不同）。
     */
    val shizukuDisconnectAlertEnabled: Flow<Boolean> =
        dataStore.data.map { it[SHIZUKU_DISCONNECT_ALERT_ENABLED] ?: false }

    suspend fun setShizukuDisconnectAlertEnabled(enabled: Boolean) =
        dataStore.edit { it[SHIZUKU_DISCONNECT_ALERT_ENABLED] = enabled }

    /** 批 14e：最近一次发送 Shizuku 掉线提醒的时间戳（毫秒），用于 24h 冷却去重；恢复后清空。 */
    val lastShizukuDisconnectAlertMs: Flow<Long?> =
        dataStore.data.map { it[LAST_SHIZUKU_DISCONNECT_ALERT_MS] }

    suspend fun setLastShizukuDisconnectAlertMs(ms: Long?) = dataStore.edit { prefs ->
        if (ms == null) prefs.remove(LAST_SHIZUKU_DISCONNECT_ALERT_MS)
        else prefs[LAST_SHIZUKU_DISCONNECT_ALERT_MS] = ms
    }

    // ---- 批 14b（§5.11）：AI 分析非机密配置（默认关闭，仅存本机，不进备份 JSON）----

    val aiEnabled: Flow<Boolean> = dataStore.data.map { it[AI_ENABLED] ?: false }
    suspend fun setAiEnabled(enabled: Boolean) = dataStore.edit { it[AI_ENABLED] = enabled }

    val aiBaseUrl: Flow<String> = dataStore.data.map { it[AI_BASE_URL].orEmpty() }
    suspend fun setAiBaseUrl(url: String) = dataStore.edit { it[AI_BASE_URL] = url.trim() }

    val aiModel: Flow<String> = dataStore.data.map { it[AI_MODEL].orEmpty() }
    suspend fun setAiModel(model: String) = dataStore.edit { it[AI_MODEL] = model.trim() }

    val aiIncludeAppNames: Flow<Boolean> = dataStore.data.map { it[AI_INCLUDE_APP_NAMES] ?: false }
    suspend fun setAiIncludeAppNames(include: Boolean) =
        dataStore.edit { it[AI_INCLUDE_APP_NAMES] = include }

    suspend fun setAiConfig(baseUrl: String, model: String) = dataStore.edit {
        it[AI_BASE_URL] = baseUrl.trim()
        it[AI_MODEL] = model.trim()
    }

    val aiActivePreset: Flow<String> = dataStore.data.map { it[AI_ACTIVE_PRESET].orEmpty() }
    suspend fun setAiActivePreset(presetId: String) =
        dataStore.edit { it[AI_ACTIVE_PRESET] = presetId.trim() }

    val aiProfilesJson: Flow<String> = dataStore.data.map { it[AI_PROFILES_JSON].orEmpty() }
    suspend fun setAiProfilesJson(json: String) =
        dataStore.edit { it[AI_PROFILES_JSON] = json }

    val aiAnalysisStyle: Flow<String> = dataStore.data.map { it[AI_ANALYSIS_STYLE] ?: "balanced" }
    suspend fun setAiAnalysisStyle(styleId: String) =
        dataStore.edit { it[AI_ANALYSIS_STYLE] = styleId.trim() }

    val aiCustomInstruction: Flow<String> = dataStore.data.map { it[AI_CUSTOM_INSTRUCTION].orEmpty() }
    suspend fun setAiCustomInstruction(text: String) =
        dataStore.edit { it[AI_CUSTOM_INSTRUCTION] = text.trim() }

    val aiPrivacyConfirmed: Flow<Boolean> = dataStore.data.map { it[AI_PRIVACY_CONFIRMED] ?: false }
    suspend fun setAiPrivacyConfirmed(confirmed: Boolean) =
        dataStore.edit { it[AI_PRIVACY_CONFIRMED] = confirmed }

    // F-02：检查更新配置（默认关闭，严格遵守零静默联网红线）
    val autoCheckUpdate: Flow<Boolean> = dataStore.data.map { it[AUTO_CHECK_UPDATE] ?: false }
    suspend fun setAutoCheckUpdate(enabled: Boolean) =
        dataStore.edit { it[AUTO_CHECK_UPDATE] = enabled }

    val lastUpdateCheckAtMs: Flow<Long> = dataStore.data.map { it[LAST_UPDATE_CHECK_AT_MS] ?: 0L }
    suspend fun setLastUpdateCheckAtMs(timestampMs: Long) =
        dataStore.edit { it[LAST_UPDATE_CHECK_AT_MS] = timestampMs }

    val ignoredUpdateTag: Flow<String> = dataStore.data.map { it[IGNORED_UPDATE_TAG].orEmpty() }
    suspend fun setIgnoredUpdateTag(tag: String) =
        dataStore.edit { it[IGNORED_UPDATE_TAG] = tag.trim() }

    companion object {
        /** §5.8 设置默认值：每日目标 240 分钟（与 AppViewModel.DEFAULT_GOAL_MIN 一致）。 */
        const val DEFAULT_GOAL_MIN = 240

        private val DAILY_GOAL_MIN = intPreferencesKey("daily_goal_min")
        private val PULL_FREQUENCY = stringPreferencesKey("pull_frequency")
        private val THEME_VARIANT = stringPreferencesKey("theme_variant")
        private val APP_LANGUAGE = stringPreferencesKey("app_language")
        private val DARK_THEME = booleanPreferencesKey("dark_theme")
        private val THEME_MODE = stringPreferencesKey("theme_mode")
        private val DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
        private val LOW_USAGE_THRESHOLD_MIN = intPreferencesKey("low_usage_threshold_min")
        private val CATEGORY_OVERRIDES = stringSetPreferencesKey("category_overrides")
        private val CUSTOM_CATEGORIES = stringPreferencesKey("custom_categories")
        private val CUSTOM_CATEGORY_OVERRIDES = stringSetPreferencesKey("custom_category_overrides")
        private val EXCLUDED_PACKAGES = stringSetPreferencesKey("excluded_packages")
        private val SHIZUKU_DISCONNECT_ALERT_ENABLED = booleanPreferencesKey("shizuku_disconnect_alert_enabled")
        private val LAST_SHIZUKU_DISCONNECT_ALERT_MS = androidx.datastore.preferences.core.longPreferencesKey("last_shizuku_disconnect_alert_ms")
        private val ONBOARDING_DONE = booleanPreferencesKey("onboarding_done")
        private val CUSTOM_THEME_SEED = androidx.datastore.preferences.core.longPreferencesKey("custom_theme_seed")
        private val WEBDAV_URL = stringPreferencesKey("webdav_url")
        private val WEBDAV_USERNAME = stringPreferencesKey("webdav_username")
        private val WEBDAV_REMOTE_DIR = stringPreferencesKey("webdav_remote_dir")
        private val SYNC_FREQUENCY = stringPreferencesKey("sync_frequency")
        private val SYNC_WIFI_ONLY = booleanPreferencesKey("sync_wifi_only")
        private val SYNC_LAST_AT = androidx.datastore.preferences.core.longPreferencesKey("sync_last_at")
        private val SYNC_LAST_OK = booleanPreferencesKey("sync_last_ok")
        private val SYNC_LAST_MESSAGE = stringPreferencesKey("sync_last_message")
        // 批 8b-2：Google Drive 非机密配置与独立同步状态（与 WebDAV 彻底隔离）
        private val GDRIVE_CLIENT_ID = stringPreferencesKey("gdrive_client_id")
        private val GDRIVE_ACCOUNT_EMAIL = stringPreferencesKey("gdrive_account_email")
        private val GDRIVE_SYNC_FREQUENCY = stringPreferencesKey("gdrive_sync_frequency")
        private val GDRIVE_SYNC_WIFI_ONLY = booleanPreferencesKey("gdrive_sync_wifi_only")
        private val GDRIVE_SYNC_LAST_AT = androidx.datastore.preferences.core.longPreferencesKey("gdrive_sync_last_at")
        private val GDRIVE_SYNC_LAST_OK = booleanPreferencesKey("gdrive_sync_last_ok")
        private val GDRIVE_SYNC_LAST_MESSAGE = stringPreferencesKey("gdrive_sync_last_message")
        private val DEVICE_ID = stringPreferencesKey("device_id")
        private val DEVICE_NICKNAME = stringPreferencesKey("device_nickname")
        // CR-21 ②③：当前设备指针 + 跨设备合并记账（都不进备份 JSON）
        private val CURRENT_DEVICE_ID = stringPreferencesKey("current_device_id")
        private val MERGE_LEDGER = stringSetPreferencesKey("merge_ledger")
        private val WALLPAPER_ENABLED = booleanPreferencesKey("wallpaper_enabled")
        private val WALLPAPER_DIM = intPreferencesKey("wallpaper_dim")
        private val WALLPAPER_BLUR = intPreferencesKey("wallpaper_blur")
        private val WALLPAPER_BRIGHTNESS = intPreferencesKey("wallpaper_brightness")
        private val WALLPAPER_CROP_SCALE = floatPreferencesKey("wallpaper_crop_scale")
        private val WALLPAPER_CROP_TX = floatPreferencesKey("wallpaper_crop_tx")
        private val WALLPAPER_CROP_TY = floatPreferencesKey("wallpaper_crop_ty")
        // CR-20 ②：壁纸主色与配色范围（不 JSON 备份）
        private val WALLPAPER_SEED = intPreferencesKey("wallpaper_seed")
        private val WALLPAPER_COLOR_SCOPE = stringPreferencesKey("wallpaper_color_scope")
        // CR-30 §7-30：周期总结提醒（默认关闭）
        private val WEEKLY_REMINDER_ENABLED = booleanPreferencesKey("weekly_reminder_enabled")
        private val MONTHLY_REMINDER_ENABLED = booleanPreferencesKey("monthly_reminder_enabled")
        private val REMINDER_HOUR = intPreferencesKey("reminder_hour")
        private val REMINDER_MINUTE = intPreferencesKey("reminder_minute")
        private val LAST_WEEKLY_REMINDER_KEY = stringPreferencesKey("last_weekly_reminder_key")
        private val LAST_MONTHLY_REMINDER_KEY = stringPreferencesKey("last_monthly_reminder_key")
        // 批 14b：AI 分析（默认关闭，不进备份）
        private val AI_ENABLED = booleanPreferencesKey("ai_enabled")
        private val AI_BASE_URL = stringPreferencesKey("ai_base_url")
        private val AI_MODEL = stringPreferencesKey("ai_model")
        private val AI_INCLUDE_APP_NAMES = booleanPreferencesKey("ai_include_app_names")
        private val AI_ACTIVE_PRESET = stringPreferencesKey("ai_active_preset")
        private val AI_PROFILES_JSON = stringPreferencesKey("ai_profiles_json")
        private val AI_ANALYSIS_STYLE = stringPreferencesKey("ai_analysis_style")
        private val AI_CUSTOM_INSTRUCTION = stringPreferencesKey("ai_custom_instruction")
        private val AI_PRIVACY_CONFIRMED = booleanPreferencesKey("ai_privacy_confirmed")
        // F-02：检查更新（默认关闭）
        private val AUTO_CHECK_UPDATE = booleanPreferencesKey("auto_check_update")
        private val LAST_UPDATE_CHECK_AT_MS = androidx.datastore.preferences.core.longPreferencesKey("last_update_check_at_ms")
        private val IGNORED_UPDATE_TAG = stringPreferencesKey("ignored_update_tag")
    }
}

/**
 * §2.1/§5.8：后台拉取频率。
 *
 * 系统只保留约 10 个滚动日（§2.1），所以**最慢**也必须每天拉一次——这三档不是
 * 「随便给几个选项」，而是「至少一天一次」到「更保险」的区间：
 * 9 天窗口 + 一天一次的余量已经很紧，12/6 小时只是给爱关机的人留的双保险。
 */
/** 批 14c：日夜间外观模式（默认跟随系统，兼容旧版 `dark_theme` 布尔值）。 */
enum class ThemeMode(val label: String) {
    SYSTEM("跟随系统"),
    LIGHT("浅色"),
    DARK("深色");

    fun resolveDark(systemDark: Boolean): Boolean = when (this) {
        SYSTEM -> systemDark
        LIGHT -> false
        DARK -> true
    }
}

enum class PullFrequency(val label: String, val hours: Long) {
    DAILY("每天", 24),
    TWELVE_HOURS("每 12 小时", 12),
    SIX_HOURS("每 6 小时", 6);

    companion object {
        fun of(raw: String?): PullFrequency =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: DAILY
    }
}

/**
 * §5.8 / §7-23：低使用阈值的**唯一口径**（1–24 小时，分钟存储）。
 *
 * 之前设置页只给 1/2/3/4 四档，但阈值还会从备份 / 旧配置 / DataStore 直接读出来，
 * 这些入口都可能带进越界值。夹取放在存取两端，UI 与外部导入都不必各自记一遍范围。
 */
internal object LowUsageThreshold {
    const val MIN_HOURS = 1
    const val MAX_HOURS = 24

    /** 分钟 → 分钟（夹到 60..1440）。 */
    fun clampMinutes(value: Int): Int = value.coerceIn(MIN_HOURS * 60, MAX_HOURS * 60)

    /** 分钟 → 小时档位（UI 滑杆用）。 */
    fun hoursOf(minutes: Int): Int =
        (clampMinutes(minutes) / 60).coerceIn(MIN_HOURS, MAX_HOURS)

    /** 小时 → 分钟（写入用）。 */
    fun minutesOf(hours: Int): Int =
        hours.coerceIn(MIN_HOURS, MAX_HOURS) * 60
}


/**
 * §5.10 自动同步频率（默认关闭）。手动下拉成功在「每次成功拉取后」档同样触发上传（C10）；
 * 「每 1/3/7 天」按时间窗口判断，不因手动刷新提前或推迟。
 */
enum class SyncFrequency(val label: String, val days: Long) {
    OFF("关闭", 0),
    EVERY_PULL("每次拉取", 0),
    EVERY_1_DAY("每日", 1),
    EVERY_3_DAYS("每 3 天", 3),
    EVERY_7_DAYS("每 7 天", 7);

    companion object {
        fun of(raw: String?): SyncFrequency =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: OFF
    }
}

/** v1.1.0：自定义应用分类的命名与数量校验规则（纯 Kotlin，JVM 可测）。 */
object CustomCategoryRules {
    const val MAX_COUNT = 20
    const val MAX_LENGTH = 12

    fun normalize(raw: String): String =
        raw.trim().replace(Regex("\\s+"), " ")

    fun validate(
        name: String,
        existing: List<String>,
        ignoreName: String? = null
    ): String? {
        val clean = normalize(name)
        if (clean.isEmpty()) return "分类名称不能为空"
        if (clean.length > MAX_LENGTH) return "分类名称最多 $MAX_LENGTH 个字"
        if (AppCategory.entries.any { it.label == clean }) return "与内置分类「$clean」重名"
        if (existing.any { it == clean && it != ignoreName }) return "已存在同名分类「$clean」"
        if (ignoreName == null && existing.size >= MAX_COUNT) return "最多创建 $MAX_COUNT 个自定义分类"
        return null
    }
}
