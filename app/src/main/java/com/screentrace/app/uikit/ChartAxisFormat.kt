package com.screentrace.app.uikit

/**
 * 共享柱图 Y 轴刻度格式化（B-06）：
 * - `<= 0` → `"0"`
 * - 整点小时 → `"Nh"`（如 `60` → `"1h"`）
 * - 半点小时 → `"N.5h"`（如 `90` → `"1.5h"`, `330` → `"5.5h"`）
 * - 其余大于 60 分钟 → `"XhYm"`（如 `75` → `"1h15m"`，修复旧版截断成 `1.2h`）
 * - 小于 60 分钟 → `"Nm"`（如 `45` → `"45m"`）
 */
object ChartAxisFormat {
    fun formatMinutes(minutes: Int): String = when {
        minutes <= 0 -> "0"
        minutes % 60 == 0 -> "${minutes / 60}h"
        minutes % 60 == 30 -> "${minutes / 60}.5h"
        minutes > 60 -> "${minutes / 60}h${minutes % 60}m"
        else -> "${minutes}m"
    }
}
