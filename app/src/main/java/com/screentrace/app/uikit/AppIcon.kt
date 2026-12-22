package com.screentrace.app.uikit

import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.screentrace.app.theme.FreshType
import com.screentrace.app.theme.LocalFreshPalette
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 进程级图标内存缓存：避免每次打开「应用分类 / 统计排除 / 全部应用」时在主线程同步解码
 * 上百个应用图标导致页面卡顿 1 秒。
 */
private val MASKED_PKG_REGEX = Regex("^_masked_(\\d+)_$")

private object AppIconCache {
    private val bitmaps = object : LruCache<String, ImageBitmap>(256) {}
    private val missing = ConcurrentHashMap.newKeySet<String>()

    fun get(key: String): ImageBitmap? = bitmaps.get(key)
    fun isMissing(key: String): Boolean = missing.contains(key)
    fun put(key: String, bmp: ImageBitmap) {
        missing.remove(key)
        bitmaps.put(key, bmp)
    }
    fun markMissing(key: String) {
        missing.add(key)
    }
}

/**
 * §5.7 应用行真图标：`PackageManager.getApplicationIcon` 优先，失败回退首字母占位。
 *
 * 失败是**正常路径**而不是异常路径：Android 11+ 受包可见性限制（清单里声明了
 * `MAIN/LAUNCHER` 的 `<queries>`，覆盖有桌面入口的应用），应用被卸载、图标资源损坏、
 * 或包名是系统伪条目（如 `android`）时都会抛，这里一律回退首字母，绝不因此崩页面。
 *
 * 命中缓存时同步零闪烁渲染；未命中时先展示首字母占位并在 IO 线程异步解码，避免阻塞转场动画。
 */
@Composable
fun AppIcon(
    pkg: String,
    name: String,
    modifier: Modifier = Modifier,
    size: Dp = 42.dp
) {
    val palette = LocalFreshPalette.current
    val shape = RoundedCornerShape(size * 0.36f)
    // B-08：脱敏包名（_masked_N_）直接渲染柔和主色圆底序号徽章（1 / 2 / 3…），不显示裸汉字「应」
    val maskedRank = remember(pkg) {
        MASKED_PKG_REGEX.matchEntire(pkg)?.groupValues?.getOrNull(1)
    }
    if (maskedRank != null) {
        Box(
            modifier = modifier
                .size(size)
                .clip(shape)
                .background(palette.primary.copy(alpha = 0.12f))
                .border(1.dp, palette.primary.copy(alpha = 0.24f), shape),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = maskedRank,
                style = FreshType.label.copy(
                    fontSize = (size.value * 0.42f).coerceIn(11f, 20f).sp,
                    fontWeight = FontWeight.SemiBold
                ),
                color = palette.primary,
                maxLines = 1
            )
        }
        return
    }

    val context = LocalContext.current
    val px = (size.value * 2).toInt().coerceIn(48, 192)
    val cacheKey = "$pkg:$px"
    // 必须用 remember(cacheKey) 绑定状态：produceState 在 key 变化时不会重置旧 value，
    // 应用顺序变化时会保留上一个包名的图标导致图标与名称错位。
    var bitmap by remember(cacheKey) { mutableStateOf(AppIconCache.get(cacheKey)) }
    LaunchedEffect(cacheKey) {
        if (bitmap != null || AppIconCache.isMissing(cacheKey)) return@LaunchedEffect
        val loaded = withContext(Dispatchers.IO) {
            runCatching {
                val drawable = context.packageManager.getApplicationIcon(pkg)
                Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888).also { bmp ->
                    drawable.setBounds(0, 0, px, px)
                    drawable.draw(Canvas(bmp))
                }.asImageBitmap()
            }.getOrNull()
        }
        if (loaded != null) {
            AppIconCache.put(cacheKey, loaded)
            bitmap = loaded
        } else {
            AppIconCache.markMissing(cacheKey)
        }
    }

    val bmp = bitmap
    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .then(
                if (bmp != null) {
                    Modifier.background(palette.surfaceVariant)
                } else {
                    // U-13：无图标普通应用采用低饱和浅底 + 极细圆角描边 + 柔和主色居中单字
                    Modifier
                        .background(palette.primary.copy(alpha = 0.08f))
                        .border(1.dp, palette.outline.copy(alpha = 0.12f), shape)
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        if (bmp != null) {
            Image(bitmap = bmp, contentDescription = null, modifier = Modifier.size(size))
        } else {
            Text(
                text = name.firstOrNull()?.uppercase() ?: "?",
                style = FreshType.label.copy(
                    fontSize = (size.value * 0.40f).coerceIn(11f, 20f).sp,
                    fontWeight = FontWeight.SemiBold
                ),
                color = palette.primary.copy(alpha = 0.80f),
                maxLines = 1
            )
        }
    }
}
