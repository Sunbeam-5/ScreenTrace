package com.screentrace.app.data

import android.content.pm.PackageManager
import java.util.concurrent.ConcurrentHashMap

/**
 * §3-8 展示名解析：`PackageManager.getApplicationLabel` 优先，回退内置映射（[com.screentrace.app.data.parse.AppNames]）。
 *
 * 质量加固 #3：同一实例被入库管线（IO 线程）与仓库读路径多协程共享，
 * 使用 [ConcurrentHashMap] + 空值哨兵保证线程安全。
 */
class AppLabelResolver(private val pm: PackageManager) : (String) -> String? {

    private val cache = ConcurrentHashMap<String, String>()

    /** 拿不到真实标签时返回 null（调用方回退映射表再回退包名）。 */
    override fun invoke(pkg: String): String? {
        val cached = cache[pkg]
        if (cached != null) return cached.takeUnless { it == NULL_SENTINEL }
        val loaded = load(pkg)
        val stored = loaded ?: NULL_SENTINEL
        val existing = cache.putIfAbsent(pkg, stored)
        val effective = existing ?: stored
        return effective.takeUnless { it == NULL_SENTINEL }
    }

    private fun load(pkg: String): String? = runCatching {
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString().trim()
    }.getOrNull()?.takeIf { it.isNotBlank() && it != pkg }

    companion object {
        private const val NULL_SENTINEL = "\u0000"
    }
}
