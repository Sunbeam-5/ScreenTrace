package com.screentrace.app.ui

import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import com.screentrace.app.contract.AppCategory
import com.screentrace.app.contract.AppCategoryRow
import com.screentrace.app.contract.AppDetailData
import com.screentrace.app.contract.DateSelection
import com.screentrace.app.contract.UsageRepository
import com.screentrace.app.data.prefs.CustomCategoryRules
import com.screentrace.app.data.prefs.SettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * TD-05：应用分类、自定义分类、统计排除包名与单应用详情协作者（从 [AppViewModel] 抽离）。
 */
internal class CategoryExclusionController(
    private val scope: CoroutineScope,
    private val repository: UsageRepository,
    private val settings: SettingsStore?,
    private val currentPage: () -> AppPage,
    private val showNotice: (String) -> Unit,
    private val persist: (onDone: (() -> Unit)?, block: suspend (SettingsStore) -> Unit) -> Unit,
    private val onReloadAll: () -> Unit
) {
    /** 应用分类管理列表（§5.8「权限与数据」组）。 */
    private val _appCategories = mutableStateOf(LoadState<List<AppCategoryRow>>(loading = true))
    val appCategories: State<LoadState<List<AppCategoryRow>>> = _appCategories

    /** v1.1.0：用户自定义应用分类名称列表。 */
    private val _customCategories = mutableStateOf<List<String>>(emptyList())
    val customCategories: State<List<String>> = _customCategories

    /** 批 14d（2A）：统计排除包名集合。 */
    private val _excludedPackages = mutableStateOf<Set<String>>(emptySet())
    val excludedPackages: State<Set<String>> = _excludedPackages

    /** 批 14d（1A）：单应用详情页状态与周期（7 / 30 天）。 */
    private val _appDetailState = mutableStateOf<LoadState<AppDetailData>>(LoadState())
    val appDetailState: State<LoadState<AppDetailData>> = _appDetailState
    private val _appDetailDays = mutableStateOf(7)
    val appDetailDays: State<Int> = _appDetailDays
    private var appDetailJob: Job? = null
    private val appDetailCache = mutableMapOf<Pair<String, Int>, AppDetailData>()

    fun observeSettings(store: SettingsStore) {
        scope.launch {
            runCatching {
                store.excludedPackages.collect { pkgs ->
                    if (pkgs != _excludedPackages.value) {
                        _excludedPackages.value = pkgs
                        onReloadAll()
                    }
                }
            }
        }
        scope.launch {
            runCatching {
                store.customCategories.collect { list ->
                    if (list != _customCategories.value) {
                        _customCategories.value = list
                    }
                }
            }
        }
    }

    fun invalidateCache() {
        appDetailCache.clear()
    }

    fun loadAppCategories() {
        scope.launch {
            val rows = runCatching { repository.appCategories() }.getOrDefault(emptyList())
            _appCategories.value = LoadState(data = rows)
        }
    }

    /**
     * 改分类：写覆盖 + 重读列表 + 重算四页。
     *
     * 为什么要 loadAll：排行页与详情页的分类标签直接来自读库时的覆盖叠加（§4），
     * 不重算就会出现「分类页已经改了、排行页还是旧标签」。
     */
    fun setAppCategory(pkg: String, category: AppCategory) {
        persist(
            {
                loadAppCategories()
                val cur = currentPage()
                if (cur is AppPage.AppDetail && cur.pkg == pkg) {
                    loadAppDetail(pkg, _appDetailDays.value)
                }
                onReloadAll()
            }
        ) { it.setCategoryOverride(pkg, category) }
    }

    /** v1.1.0：为应用指定自定义分类。 */
    fun setAppCustomCategory(pkg: String, customCategoryName: String) {
        persist(
            {
                loadAppCategories()
                val cur = currentPage()
                if (cur is AppPage.AppDetail && cur.pkg == pkg) {
                    loadAppDetail(pkg, _appDetailDays.value)
                }
                onReloadAll()
            }
        ) { it.setCustomCategoryOverride(pkg, customCategoryName) }
    }

    /** v1.1.0：新增自定义分类（校验名称长度、去重与上限）。 */
    fun addCustomCategory(rawName: String) {
        val store = settings ?: return
        scope.launch {
            val err = runCatching { store.addCustomCategory(rawName) }
                .getOrElse { "分类新增失败：${it.message ?: "未知错误"}" }
            if (err != null) {
                showNotice(err)
            } else {
                val clean = CustomCategoryRules.normalize(rawName)
                showNotice("已新增分类「$clean」")
                loadAppCategories()
            }
        }
    }

    /** v1.1.0：重命名自定义分类，并联动更新已分配应用的分类标签。 */
    fun renameCustomCategory(oldName: String, newRawName: String) {
        val store = settings ?: return
        scope.launch {
            val err = runCatching { store.renameCustomCategory(oldName, newRawName) }
                .getOrElse { "重命名失败：${it.message ?: "未知错误"}" }
            if (err != null) {
                showNotice(err)
            } else {
                val clean = CustomCategoryRules.normalize(newRawName)
                showNotice("已将「$oldName」重命名为「$clean」")
                loadAppCategories()
                val cur = currentPage()
                if (cur is AppPage.AppDetail) {
                    loadAppDetail(cur.pkg, _appDetailDays.value)
                }
                onReloadAll()
            }
        }
    }

    /** v1.1.0：删除自定义分类，原归属应用回退至内置分类。 */
    fun deleteCustomCategory(name: String) {
        val store = settings ?: return
        scope.launch {
            runCatching { store.deleteCustomCategory(name) }
                .onSuccess {
                    showNotice("已删除分类「$name」，相关应用已恢复默认分类")
                    loadAppCategories()
                    val cur = currentPage()
                    if (cur is AppPage.AppDetail) {
                        loadAppDetail(cur.pkg, _appDetailDays.value)
                    }
                    onReloadAll()
                }
                .onFailure {
                    showNotice("删除分类失败：${it.message ?: "未知错误"}")
                }
        }
    }

    /** 批 14d（1A）：准备打开单应用详情页（复位周期并命中缓存预览）。 */
    fun prepareOpenAppDetail(pkg: String) {
        _appDetailDays.value = 7
        appDetailCache[pkg to 7]?.let { cached ->
            _appDetailState.value = LoadState(data = cached)
        }
    }

    fun setAppDetailDays(days: Int) {
        val target = if (days == 30) 30 else 7
        _appDetailDays.value = target
        val cur = currentPage() as? AppPage.AppDetail ?: return
        appDetailCache[cur.pkg to target]?.let { cached ->
            _appDetailState.value = LoadState(data = cached)
        }
        loadAppDetail(cur.pkg, target)
    }

    fun loadAppDetail(pkg: String? = null, days: Int = _appDetailDays.value) {
        val targetPkg = pkg ?: (currentPage() as? AppPage.AppDetail)?.pkg ?: return
        val selection = DateSelection.lastDays(days)
        val cached = appDetailCache[targetPkg to days]
        val hasExisting = _appDetailState.value.data?.pkg == targetPkg || cached != null
        if (cached != null) {
            _appDetailState.value = LoadState(data = cached)
        } else if (!hasExisting) {
            _appDetailState.value = LoadState(loading = true)
        }
        appDetailJob?.cancel()
        appDetailJob = scope.launch {
            try {
                val detail = withContext(Dispatchers.IO) {
                    repository.appDetail(targetPkg, selection)
                }
                if (detail != null) {
                    appDetailCache[targetPkg to days] = detail
                }
                _appDetailState.value = LoadState(data = detail)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _appDetailState.value = LoadState(error = e.message ?: "加载应用详情失败")
            }
        }
    }

    fun setPackageExcluded(pkg: String, excluded: Boolean) {
        val clean = pkg.trim()
        if (clean.isEmpty()) return
        _excludedPackages.value = if (excluded) {
            _excludedPackages.value + clean
        } else {
            _excludedPackages.value - clean
        }
        persist(
            {
                val cur = currentPage()
                if (cur is AppPage.AppDetail && cur.pkg == clean) {
                    loadAppDetail(clean, _appDetailDays.value)
                }
                onReloadAll()
            }
        ) { it.setPackageExcluded(clean, excluded) }
        showNotice(if (excluded) "已保存 · 已从统计展示中排除" else "已保存 · 已恢复计入统计展示")
    }
}
