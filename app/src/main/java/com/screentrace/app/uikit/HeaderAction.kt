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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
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
internal fun AssistantIcon(
    tint: Color = LocalFreshPalette.current.onSurface,
    size: Dp = 22.dp
) {
    Canvas(modifier = Modifier.size(size)) {
        val stroke = (size.value * 0.086f).dp.toPx()
        val w = this.size.width
        val h = this.size.height
        val r = this.size.width * 0.20f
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
            color = tint,
            style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
        // 对话气泡内四角星（简洁极简线条）
        val cx = w * 0.50f
        val cy = h * 0.44f
        val arm = w * 0.14f
        drawLine(
            color = tint,
            start = Offset(cx, cy - arm),
            end = Offset(cx, cy + arm),
            strokeWidth = stroke * 0.85f,
            cap = StrokeCap.Round
        )
        drawLine(
            color = tint,
            start = Offset(cx - arm, cy),
            end = Offset(cx + arm, cy),
            strokeWidth = stroke * 0.85f,
            cap = StrokeCap.Round
        )
    }
}

/** U-03：极简云备份线性图标（替换语义错配的 DateRange，零新增依赖）。 */
@Composable
internal fun CloudBackupIcon(
    tint: Color = LocalFreshPalette.current.primary,
    size: Dp = 19.dp
) {
    Canvas(modifier = Modifier.size(size)) {
        val stroke = (size.value * 0.088f).dp.toPx()
        val w = this.size.width
        val h = this.size.height
        val cloud = Path().apply {
            moveTo(w * 0.28f, h * 0.72f)
            lineTo(w * 0.74f, h * 0.72f)
            cubicTo(w * 0.89f, h * 0.72f, w * 0.90f, h * 0.48f, w * 0.74f, h * 0.47f)
            cubicTo(w * 0.72f, h * 0.26f, w * 0.44f, h * 0.22f, w * 0.36f, h * 0.40f)
            cubicTo(w * 0.20f, h * 0.38f, w * 0.12f, h * 0.52f, w * 0.14f, h * 0.62f)
            cubicTo(w * 0.16f, h * 0.69f, w * 0.21f, h * 0.72f, w * 0.28f, h * 0.72f)
            close()
        }
        drawPath(
            path = cloud,
            color = tint,
            style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
        // 小型上传箭头
        val ax = w * 0.50f
        drawLine(tint, Offset(ax, h * 0.60f), Offset(ax, h * 0.44f), strokeWidth = stroke * 0.88f, cap = StrokeCap.Round)
        drawLine(tint, Offset(ax - w * 0.09f, h * 0.52f), Offset(ax, h * 0.44f), strokeWidth = stroke * 0.88f, cap = StrokeCap.Round)
        drawLine(tint, Offset(ax + w * 0.09f, h * 0.52f), Offset(ax, h * 0.44f), strokeWidth = stroke * 0.88f, cap = StrokeCap.Round)
    }
}

/** U-03：极简目标仪表环图标（替换 Refresh，语义对齐「数据与目标」）。 */
@Composable
internal fun TargetGaugeIcon(
    tint: Color = LocalFreshPalette.current.primary,
    size: Dp = 19.dp
) {
    Canvas(modifier = Modifier.size(size)) {
        val stroke = (size.value * 0.09f).dp.toPx()
        val inset = stroke * 1.4f
        val arcSize = Size(this.size.width - inset * 2, this.size.height - inset * 2)
        drawArc(
            color = tint.copy(alpha = 0.28f),
            startAngle = 0f,
            sweepAngle = 360f,
            useCenter = false,
            topLeft = Offset(inset, inset),
            size = arcSize,
            style = Stroke(width = stroke, cap = StrokeCap.Round)
        )
        drawArc(
            color = tint,
            startAngle = -90f,
            sweepAngle = 245f,
            useCenter = false,
            topLeft = Offset(inset, inset),
            size = arcSize,
            style = Stroke(width = stroke, cap = StrokeCap.Round)
        )
        drawCircle(
            color = tint,
            radius = this.size.width * 0.13f,
            center = Offset(this.size.width / 2f, this.size.height / 2f)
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
