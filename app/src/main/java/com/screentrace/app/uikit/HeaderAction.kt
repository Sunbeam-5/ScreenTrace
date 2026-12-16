package com.screentrace.app.uikit

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.screentrace.app.theme.LocalFreshPalette

/**
 * 顶栏按钮的**目标入口**（CR-20 ①）。
 *
 * 枚举本身携带目标，是为了让「不设无动作的假按钮」这条红线在**编译期**就成立：
 * `AppNav` 按 [HeaderAction] 穷举接线，少接一个分支就编译不过；单测再钉住
 * 「四枚动作 → 四个互不相同的真实入口」。
 */
enum class HeaderTarget {
    /** 屏迹助手全屏页（容器变换进入）。 */
    ASSISTANT_PAGE,

    /** 按归属状态的日期弹层（`DateSheet`）。 */
    DATE_SHEET,

    /** 全局界面风格弹层（`StyleSheet`）。 */
    STYLE_SHEET,

    /** 设置页（容器变换进入）。 */
    SETTINGS_PAGE
}

/**
 * §5.2 CR-20 ①：主页面顶栏**四枚独立圆按钮**的动作集合。
 *
 * 顺序即顶栏从左到右的顺序（助手 / 日期 / 主题 / 设置）。
 * 这里只定义 UI 侧的枚举与图标，不依赖 ui / data 包。
 */
enum class HeaderAction(val description: String, val target: HeaderTarget) {
    Assistant("助手", HeaderTarget.ASSISTANT_PAGE),
    Date("选择日期", HeaderTarget.DATE_SHEET),
    Theme("界面风格", HeaderTarget.STYLE_SHEET),
    Settings("设置", HeaderTarget.SETTINGS_PAGE)
}

/**
 * 顶栏按钮的图标分派。统一走 [HeaderActionButton]（同一套 40dp 圆 / 48dp 点击区 /
 * contentDescription），这里只负责「哪枚动作画哪个图标」。
 */
@Composable
internal fun HeaderActionIcon(action: HeaderAction) {
    val palette = LocalFreshPalette.current
    when (action) {
        HeaderAction.Settings -> Icon(
            imageVector = Icons.Default.Settings,
            contentDescription = null,
            tint = palette.onSurface,
            modifier = Modifier.size(22.dp)
        )
        HeaderAction.Theme -> ThemeDotsIcon()
        HeaderAction.Date -> Icon(
            imageVector = Icons.Default.DateRange,
            contentDescription = null,
            tint = palette.onSurface,
            modifier = Modifier.size(22.dp)
        )
        HeaderAction.Assistant -> AssistantIcon()
    }
}

/**
 * 「助手」自绘图标：圆角对话气泡轮廓 + 内置四角星徽标。
 * 保持极简双线轮廓风格，不引入 `icons-extended`。
 */
@Composable
internal fun AssistantIcon() {
    val palette = LocalFreshPalette.current
    Canvas(modifier = Modifier.size(22.dp)) {
        val stroke = 1.9.dp.toPx()
        val w = size.width
        val h = size.height
        val r = 4.5.dp.toPx()
        val bubble = Path().apply {
            moveTo(w * 0.14f + r, h * 0.16f)
            lineTo(w * 0.86f - r, h * 0.16f)
            quadraticBezierTo(w * 0.86f, h * 0.16f, w * 0.86f, h * 0.16f + r)
            lineTo(w * 0.86f, h * 0.72f - r)
            quadraticBezierTo(w * 0.86f, h * 0.72f, w * 0.86f - r, h * 0.72f)
            lineTo(w * 0.44f, h * 0.72f)
            lineTo(w * 0.24f, h * 0.88f)
            lineTo(w * 0.24f, h * 0.72f)
            lineTo(w * 0.14f + r, h * 0.72f)
            quadraticBezierTo(w * 0.14f, h * 0.72f, w * 0.14f, h * 0.72f - r)
            lineTo(w * 0.14f, h * 0.16f + r)
            quadraticBezierTo(w * 0.14f, h * 0.16f, w * 0.14f + r, h * 0.16f)
            close()
        }
        drawPath(
            path = bubble,
            color = palette.onSurface,
            style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
        // 对话气泡内四角星（简洁极简线条）
        val cx = w * 0.50f
        val cy = h * 0.44f
        val arm = w * 0.14f
        drawLine(
            color = palette.onSurface,
            start = Offset(cx, cy - arm),
            end = Offset(cx, cy + arm),
            strokeWidth = stroke * 0.85f,
            cap = StrokeCap.Round
        )
        drawLine(
            color = palette.onSurface,
            start = Offset(cx - arm, cy),
            end = Offset(cx + arm, cy),
            strokeWidth = stroke * 0.85f,
            cap = StrokeCap.Round
        )
    }
}

/**
 * 「切换设备」自绘图标（供设置与云同步模块复用）。
 */
@Composable
internal fun DevicesIcon() {
    val palette = LocalFreshPalette.current
    Canvas(modifier = Modifier.size(22.dp)) {
        val stroke = 2.dp.toPx()
        val radius = CornerRadius(2.5.dp.toPx())
        val w = size.width
        val h = size.height
        drawRoundRect(
            color = palette.onSurface.copy(alpha = 0.55f),
            topLeft = Offset(w * 0.42f, h * 0.10f),
            size = Size(w * 0.44f, h * 0.58f),
            cornerRadius = radius,
            style = Stroke(width = stroke)
        )
        drawRoundRect(
            color = palette.onSurface,
            topLeft = Offset(w * 0.14f, h * 0.32f),
            size = Size(w * 0.44f, h * 0.58f),
            cornerRadius = radius,
            style = Stroke(width = stroke)
        )
    }
}
