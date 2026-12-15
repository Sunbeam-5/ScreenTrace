package com.screentrace.app.ui

import android.net.Uri
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.screentrace.app.data.prefs.SettingsStore
import com.screentrace.app.data.wallpaper.WallpaperColorScope
import com.screentrace.app.data.wallpaper.WallpaperConfig
import com.screentrace.app.data.wallpaper.WallpaperStore
import com.screentrace.app.data.wallpaper.WallpaperTuning
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * TD-05：壁纸状态与裁切/落盘协作者（从 [AppViewModel] 抽离，单份位图 + 单份参数）。
 */
internal class WallpaperController(
    private val scope: CoroutineScope,
    private val settings: SettingsStore?,
    private val wallpaperStore: WallpaperStore?,
    private val onWidgetRefresh: (() -> Unit)?
) {
    private val _wallpaperBitmap = mutableStateOf<ImageBitmap?>(null)
    val wallpaperBitmap: State<ImageBitmap?> = _wallpaperBitmap

    private val _wallpaperConfig = mutableStateOf(WallpaperConfig())
    val wallpaperConfig: State<WallpaperConfig> = _wallpaperConfig

    private val _pendingWallpaperPick = mutableStateOf<AppViewModel.PendingWallpaperPick?>(null)
    val pendingWallpaperPick: State<AppViewModel.PendingWallpaperPick?> = _pendingWallpaperPick

    /** 设置页卡片内的就地反馈（成功/失败都不弹全局横幅）。 */
    private val _wallpaperMessage = mutableStateOf<String?>(null)
    val wallpaperMessage: State<String?> = _wallpaperMessage

    fun consumeWallpaperMessage() {
        _wallpaperMessage.value = null
    }

    fun observeSettings(store: SettingsStore) {
        // 批 E：壁纸参数走 DataStore，图片本体只存私有 no_backup 目录
        scope.launch {
            runCatching { store.wallpaper.collect { _wallpaperConfig.value = it } }
        }
    }

    /** 冷启动只解码一次，之后整棵 Compose 树共用这一份 ImageBitmap。 */
    fun loadWallpaper() {
        val store = wallpaperStore ?: return
        scope.launch {
            val current = _wallpaperConfig.value
            val loaded = withContext(Dispatchers.IO) {
                if (!store.exists()) return@withContext null
                val raw = store.loadBitmap() ?: return@withContext null
                // CR-30 §7-65：复用同一次解码的 Bitmap 补算缺失主色，避免二次解码与临时大图驻留
                val seed = if (current.enabled && current.seedColor == 0) {
                    store.analyze(raw).seedColor
                } else {
                    0
                }
                raw.asImageBitmap() to seed
            }
            _wallpaperBitmap.value = loaded?.first
            val seed = loaded?.second ?: 0
            if (loaded != null && current.enabled && current.seedColor == 0 && seed != 0) {
                val next = current.copy(seedColor = seed)
                _wallpaperConfig.value = next
                runCatching { settings?.setWallpaper(next) }
            }
        }
    }

    /** 选图回调：先解码预览进入裁切页，取消或失败都保留原壁纸与参数（§5.4 失败处理）。 */
    fun onWallpaperPicked(uri: Uri?) {
        // 取消选择先返回：这个分支不该依赖 store 是否装配，测试也能直接打靶
        if (uri == null) return
        val store = wallpaperStore ?: return
        scope.launch {
            val decoded = withContext(Dispatchers.IO) { store.decodeForPreview(uri) }
            if (decoded == null) {
                _wallpaperMessage.value = "图片读取失败，已保留原壁纸"
                return@launch
            }
            val (bmp, analysis) = decoded
            _pendingWallpaperPick.value = AppViewModel.PendingWallpaperPick(
                rawBitmap = bmp,
                preview = bmp.asImageBitmap(),
                analysis = analysis
            )
        }
    }

    /** 裁切页点「应用」后正式落盘并启用新壁纸。 */
    suspend fun confirmPendingWallpaper(scale: Float, offsetX: Float, offsetY: Float) {
        val pending = _pendingWallpaperPick.value ?: return
        val store = wallpaperStore ?: return
        val ok = withContext(Dispatchers.IO) { store.writeBitmap(pending.rawBitmap) }
        _pendingWallpaperPick.value = null
        if (!ok) {
            _wallpaperMessage.value = "壁纸保存失败，已保留原壁纸"
            return
        }
        _wallpaperBitmap.value = pending.preview
        val next = _wallpaperConfig.value.copy(
            enabled = true,
            brightness = pending.analysis.brightness,
            seedColor = pending.analysis.seedColor,
            cropScale = WallpaperTuning.clampCropScale(scale),
            cropOffsetX = WallpaperTuning.clampCropOffset(offsetX),
            cropOffsetY = WallpaperTuning.clampCropOffset(offsetY)
        )
        _wallpaperConfig.value = next
        runCatching { settings?.setWallpaper(next) }
        onWidgetRefresh?.invoke()
        _wallpaperMessage.value = "壁纸已应用"
    }

    /** 裁切页取消新选壁纸：丢弃临时预览，保持原壁纸不变。 */
    fun cancelPendingWallpaper() {
        _pendingWallpaperPick.value = null
    }

    /** 质量加固 #5：滑杆拖动期间仅更新内存态预览，松手后再落盘与刷新小组件。 */
    fun previewWallpaperDim(value: Int) {
        _wallpaperConfig.value = _wallpaperConfig.value.copy(dimPercent = value)
    }

    fun previewWallpaperBlur(value: Int) {
        _wallpaperConfig.value = _wallpaperConfig.value.copy(blurDp = value)
    }

    /** 挂起写盘：滑杆松手时在协程里调用，落盘并刷新小组件。 */
    suspend fun setWallpaperDim(value: Int) = updateWallpaper { it.copy(dimPercent = value) }

    suspend fun setWallpaperBlur(value: Int) = updateWallpaper { it.copy(blurDp = value) }

    /**
     * §5.4 CR-20 ②：壁纸配色范围两套方案（仅卡片 / 整套主题）。
     * 切这个只换色板，不重新拉取数据、不改筛选、不重置滚动位置。
     */
    suspend fun setWallpaperColorScope(colorScope: WallpaperColorScope) =
        updateWallpaper { it.copy(colorScope = colorScope) }

    private suspend fun updateWallpaper(change: (WallpaperConfig) -> WallpaperConfig) {
        val next = change(_wallpaperConfig.value)
        _wallpaperConfig.value = next
        runCatching { settings?.setWallpaper(next) }
        onWidgetRefresh?.invoke()
    }

    fun clearWallpaper() {
        scope.launch {
            // 状态先乐观复位：删文件 / 写 DataStore 都在后面，且可能挂到真实 IO，
            // 不能让「恢复默认」看起来没反应（A1-④ 同类时序坑）。
            _wallpaperBitmap.value = null
            _wallpaperConfig.value = WallpaperConfig()
            _wallpaperMessage.value = "已恢复默认背景"
            runCatching { wallpaperStore?.clear() } // 只是删一个私有小文件，同步即可
            runCatching { settings?.clearWallpaper() }
            onWidgetRefresh?.invoke()
        }
    }

    /** §5.4 CR-19 ③：保存裁切（归一化偏移），挂起写盘。 */
    suspend fun setWallpaperCrop(scale: Float, offsetX: Float, offsetY: Float) {
        val next = _wallpaperConfig.value.copy(
            cropScale = WallpaperTuning.clampCropScale(scale),
            cropOffsetX = WallpaperTuning.clampCropOffset(offsetX),
            cropOffsetY = WallpaperTuning.clampCropOffset(offsetY)
        )
        _wallpaperConfig.value = next
        runCatching { settings?.setWallpaper(next) }
    }

    /** 还原默认裁切：等比盖满居中（绘制端对 1.0 自动抬升，与旧数据观感一致）。 */
    suspend fun resetWallpaperCrop() {
        val next = _wallpaperConfig.value.copy(cropScale = 1f, cropOffsetX = 0f, cropOffsetY = 0f)
        _wallpaperConfig.value = next
        runCatching { settings?.setWallpaper(next) }
    }

    /** 原子切预设/自定义种子色前，同帧退出壁纸全套主题（若当前启用）。 */
    fun exitFullThemeIfNeeded(): Boolean {
        val currentWp = _wallpaperConfig.value
        val exitFull = currentWp.enabled && currentWp.colorScope == WallpaperColorScope.FULL_THEME
        if (exitFull) {
            _wallpaperConfig.value = currentWp.copy(colorScope = WallpaperColorScope.CARDS_ONLY)
        }
        return exitFull
    }

    /** 同步切换至壁纸整套主题并返回更新后的配置供单次写盘。 */
    fun setFullTheme(): WallpaperConfig {
        val next = _wallpaperConfig.value.copy(colorScope = WallpaperColorScope.FULL_THEME)
        _wallpaperConfig.value = next
        return next
    }
}
