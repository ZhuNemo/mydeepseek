package com.simplechat.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.simplechat.app.data.StoredSettings
import com.simplechat.app.App
import com.simplechat.app.R
import com.simplechat.app.db.ConversationEntity
import com.simplechat.app.ui.chat.ChatScreen
import com.simplechat.app.ui.chat.ChatViewModel
import com.simplechat.app.ui.chat.HorizontalScrollRegions
import com.simplechat.app.ui.common.AppConfirmDialog
import com.simplechat.app.ui.common.AppShadow
import com.simplechat.app.ui.common.AppTextInputDialog
import com.simplechat.app.ui.common.MotionDurationMs
import com.simplechat.app.ui.common.MotionEasing
import com.simplechat.app.ui.common.screenTransform
import com.simplechat.app.ui.history.ConversationSearchPage
import com.simplechat.app.ui.history.HistoryDrawerContent
import com.simplechat.app.ui.history.HistoryViewModel
import com.simplechat.app.ui.history.searchResultKey
import com.simplechat.app.ui.vault.VaultScreen
import com.simplechat.app.ui.settings.SettingsScreen
import com.simplechat.app.ui.theme.LocalChatColors
import kotlinx.coroutines.launch

/**
 * 顶层路由。
 *
 * 只有两个：对话页与设置页。**搜索不在其中** —— 它不是"另一个页面"，
 * 而是抽屉自己的一种状态（见 [RootScreen] 的 `searchMode`）。
 *
 * [depth] 用来判断转场方向：更深的一层从右侧进来、退出时原路返回。
 */
private enum class Route(val depth: Int) {
    CHAT(0),
    SETTINGS(1),
    /** 保险箱（解锁后是列表）。 */
    VAULT(1),
}

/** 抽屉平时的宽度。 */
private const val DrawerWidthFraction = 0.78f

/** 抽屉圆角。撑满时必须收成 0，否则全屏面板会在四角露出底下的内容。 */
private val DrawerCorner = 16.dp

/**
 * 顶层路由与侧拉抽屉。
 *
 * 刻意**不引 Navigation 组件** —— 页面就两个，一个状态枚举足够。
 *
 * ### 搜索为什么不是一条路由
 *
 * 点搜索框时**抽屉不关**：同一个面板从 78% 撑到满屏，内容换成搜索页。
 * 全程只有**一个**运动。
 *
 * 先前是"关掉抽屉（往左跑）+ 切到搜索路由（从右边推入）" ——
 * 两个方向相反的运动同时发生，看着就是各走各的。
 * 而搜索本来就该是"把抽屉拉开看清楚"，不是"跳到另一个页面"：
 * 它的搜索框、它的列表，都在同一块面板上。
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun RootScreen(chat: ChatViewModel? = null, history: HistoryViewModel? = null) {
    val container = (LocalContext.current.applicationContext as App).container
    val scope = rememberCoroutineScope()

    val chatViewModel: ChatViewModel = chat ?: viewModel(
        factory = ChatViewModel.factory(
            chatApi = container.chatApi,
            settingsStore = container.settingsStore,
            repository = container.chatRepository,
            openCodeSessionId = container.openCodeSessionId,
        ),
    )
    val historyViewModel: HistoryViewModel = history ?: viewModel(
        factory = HistoryViewModel.factory(container.chatRepository),
    )

    val conversations by historyViewModel.conversations.collectAsStateWithLifecycle()
    val syncState by container.syncManager.state.collectAsStateWithLifecycle()
    // 上游把搜索改成了分页模型（searchPage）；我们这侧原来的 searchHits 已随之消失
    val searchPage by historyViewModel.searchPage.collectAsStateWithLifecycle()
    /*
     * 抽屉里的写库操作失败了 → 走对话页那条 banner。
     *
     * 这些动作（重命名 / 置顶 / 删除）原本是裸 `launch`：一条数据库异常就会
     * 让进程直接死掉（`viewModelScope` 没有异常处理器）。现在 HistoryViewModel
     * 把异常收成一条消息送到这里，用户至少知道"这次没成功"。
     */
    val historyError by historyViewModel.error.collectAsStateWithLifecycle()
    LaunchedEffect(historyError) {
        historyError?.let {
            chatViewModel.showBanner(it)
            historyViewModel.consumeError()
        }
    }
    val drawerState = rememberDrawerState(DrawerValue.Closed)

    /*
     * `rememberSaveable` 而不是 `remember`：换语言是 `recreate()` 整页重建，
     * 普通 `remember` 会把导航状态丢掉 —— 表现就是"切个语言，人被送回对话页"。
     * 存档过一次实例状态，重建后就还停在原来那一页（设置）。
     */
    var route by rememberSaveable { mutableStateOf(Route.CHAT) }

    /** 抽屉是否处于搜索态。见类注释：它是抽屉的状态，不是一条路由。 */
    var searchMode by rememberSaveable { mutableStateOf(false) }
    var readingSearchResult by rememberSaveable { mutableStateOf(false) }
    var openingSearchResult by remember { mutableStateOf(false) }
    var selectedSearchResultKey by rememberSaveable { mutableStateOf<String?>(null) }
    val searchListState = rememberLazyListState()
    var horizontalRegionPressed by remember { mutableStateOf(false) }
    var drawerOrigin by remember { mutableStateOf(Offset.Zero) }

    var renameTarget by remember { mutableStateOf<ConversationEntity?>(null) }
    var deleteTarget by remember { mutableStateOf<ConversationEntity?>(null) }
    /** 删除时是否连云端一起删。默认勾选 —— 只删本地的话下次同步就回来了。 */
    var deleteFromCloud by remember { mutableStateOf(true) }
    var hideTarget by remember { mutableStateOf<ConversationEntity?>(null) }
    val vaultCoroutine = rememberCoroutineScope()
    val storedSettings by container.settingsStore.flow
        .collectAsStateWithLifecycle(initialValue = StoredSettings())
    val vaultConversations by remember { container.chatRepository.observeHiddenConversations() }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    var confirmBatchDelete by remember { mutableStateOf(false) }

    // 首次进入播种内置预设
    remember { historyViewModel.seedPresets(); Unit }

    /*
     * 启动时自动同步一次（设置里默认关闭）。
     *
     * 放在 `remember` 里而不是 `LaunchedEffect`：配置页往返会让组合重新进入，
     * `LaunchedEffect(Unit)` 在那时也会重跑 —— 一次启动只该同步一次。
     */
    remember { container.syncManager.syncOnLaunchIfEnabled(); Unit }

    /*
     * 同步把某些会话换成了远端版本 → 当前打开的那条可能也在其中。
     * 这时内存里的消息树已经过期（消息 id 来自旧版本），必须从库里重读，
     * 否则接下来的发送会挂在一串库里不存在的父消息上。
     */
    LaunchedEffect(syncState.pulled) {
        if (syncState.pulled > 0) chatViewModel.refreshFromStorage()
    }

    /** 关抽屉时顺带退出多选，避免下次打开还停在选择态。 */
    fun closeDrawer() {
        historyViewModel.exitSelection()
        scope.launch { drawerState.close() }
    }

    /*
     * 返回键。优先级**从低到高**书写 ——
     * `OnBackPressedDispatcher` 是后添加的先响应，所以写在最后的优先级最高。
     *
     *   ① 设置页 → 回对话页
     *   ② 抽屉打开 → 关抽屉
     *   ③ 搜索态 → 退出搜索（抽屉保持打开）
     */

    BackHandler(enabled = route != Route.CHAT) {
        route = Route.CHAT
    }

    // Android's edge-back gesture and the back button return to the same search session.
    BackHandler(enabled = route == Route.CHAT && readingSearchResult && !drawerState.isOpen) {
        scope.launch { drawerState.open() }
    }

    /*
     * ⚠️ 这条不能省，而且**不是** Material3 帮我们做的。
     *
     * 实测：抽屉打开时按返回键，`ModalNavigationDrawer` 不消费、上面那条也
     * 是 disabled，事件一路落空到 Activity → 直接 `finish()`，用户被丢出 App。
     * （旧版本同样如此，只是没人从抽屉里按过返回键。）
     */
    BackHandler(enabled = drawerState.isOpen) {
        closeDrawer()
    }

    // 搜索态按返回 → 回抽屉列表。抽屉**保持打开** —— 用户本来就是从那儿进来的。
    BackHandler(enabled = searchMode && drawerState.isOpen) {
        historyViewModel.updateQuery("")
        searchMode = false
        readingSearchResult = false
        selectedSearchResultKey = null
    }

    // ── 抽屉：搜索时把面板从 78% 撑满 ──────────────────────
    val sheetFraction by animateFloatAsState(
        targetValue = if (searchMode) 1f else DrawerWidthFraction,
        // 弹簧：搜索态撑满时被打断（比如中途又点返回）也不会跳
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "sheetFraction",
    )
    val sheetCorner by animateDpAsState(
        targetValue = if (searchMode) 0.dp else DrawerCorner,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "sheetCorner",
    )
    val sheetShape = RoundedCornerShape(topEnd = sheetCorner, bottomEnd = sheetCorner)

    ModalNavigationDrawer(
        modifier = Modifier.onGloballyPositioned { drawerOrigin = it.boundsInRoot().topLeft }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    horizontalRegionPressed = HorizontalScrollRegions.any { it.contains(drawerOrigin + down.position) }
                    try {
                        do { val event = awaitPointerEvent(PointerEventPass.Initial) }
                        while (event.changes.any { it.pressed })
                    } finally { horizontalRegionPressed = false }
                }
            },
        drawerState = drawerState,
        // 撑满时禁止拖动：那时它已经不是"抽屉"了，往左拖会把它拖成一个奇怪的宽度
        gesturesEnabled = !horizontalRegionPressed && route == Route.CHAT && (!searchMode || (readingSearchResult && !drawerState.isOpen)),
        // 遮罩由下面 content 里的显式 scrim 画，内置 scrim 关掉，避免双层遮罩。
        scrimColor = Color.Transparent,
        drawerContent = {
            ModalDrawerSheet(
                modifier = Modifier
                    .fillMaxWidth(sheetFraction)
                    .fillMaxHeight()
                    // 抽屉自己也要"浮起来"，否则右边缘是一道生硬的白灰交界
                    .shadow(
                        elevation = AppShadow.RaisedElevation,
                        shape = sheetShape,
                        clip = false,
                        ambientColor = AppShadow.RaisedAmbient,
                        spotColor = AppShadow.RaisedSpot,
                    ),
                drawerShape = sheetShape,
                // 与抽屉内容同色，否则状态栏那一条会露出 Material 的默认容器色（淡紫）
                drawerContainerColor = LocalChatColors.current.card,
                /*
                 * 系统栏内边距**由抽屉内容自己处理**（`HistoryDrawerContent` 里
                 * 有 `statusBarsPadding` / `navigationBarsPadding`）。
                 * 两边都加会得到双倍高度，顶部那一截还会是容器的底色 —— 实测就是
                 * 抽屉顶上多出一条淡紫色带。
                 */
                windowInsets = WindowInsets(0, 0, 0, 0),
            ) {
                /*
                 * 列表 ↔ 搜索交叉淡入。
                 *
                 * 宽度正在变，内容如果硬切会像"闪一下"；
                 * 叠一层淡入淡出，视觉上就是"同一块面板换了个内容"。
                 */
                Crossfade(
                    targetState = searchMode,
                    modifier = Modifier.fillMaxSize(),
                    animationSpec = tween(MotionDurationMs, easing = MotionEasing),
                    label = "drawerContent",
                ) { searching ->
                    if (searching) {
                        ConversationSearchPage(
                            hits = searchPage.hits,
                            hasMore = searchPage.hasMore,
                            onLoadMore = historyViewModel::loadMoreSearchResults,
                            listState = searchListState,
                            autoFocus = !readingSearchResult && drawerState.targetValue == DrawerValue.Open,
                            selectedResultKey = selectedSearchResultKey,
                            query = historyViewModel.query,
                            onQueryChange = { selectedSearchResultKey = null; historyViewModel.updateQuery(it) },
                            onBack = {
                                historyViewModel.updateQuery("")
                                searchMode = false
                                readingSearchResult = false
                                selectedSearchResultKey = null
                            },
                            onClick = { hit ->
                                val keyword = historyViewModel.query.trim()
                                if (!openingSearchResult) {
                                    openingSearchResult = true
                                    selectedSearchResultKey = hit.searchResultKey
                                    readingSearchResult = true
                                    historyViewModel.exitSelection()
                                    scope.launch {
                                        try {
                                            // Let the drawer and keyboard leave before locating visible text.
                                            drawerState.close()
                                            chatViewModel.openConversation(hit.conversation.id, hit.messageId, keyword)
                                        } finally { openingSearchResult = false }
                                    }
                                }
                            },
                            onRename = { renameTarget = it },
                            onTogglePin = { historyViewModel.togglePin(it) },
                            onDelete = { deleteTarget = it },
                        )
                    } else {
                        HistoryDrawerContent(
                            conversations = conversations,
                            currentConversationId = chatViewModel.currentConversationId,
                            selectionMode = historyViewModel.selectionMode,
                            selectedIds = historyViewModel.selectedIds.toList(),
                            onSearchClick = { readingSearchResult = false; searchMode = true },
                            onClick = { conversation ->
                                closeDrawer()
                                chatViewModel.openConversation(conversation.id)
                            },
                            onEnterSelection = { historyViewModel.enterSelection(it.id) },
                            onToggleSelection = { historyViewModel.toggleSelection(it) },
                            onRename = { renameTarget = it },
                            onTogglePin = { historyViewModel.togglePin(it) },
                            onDelete = { deleteTarget = it },
                            onExitSelection = { historyViewModel.exitSelection() },
                            onPinSelected = { pinned -> historyViewModel.pinSelected(pinned) },
                            onDeleteSelected = { confirmBatchDelete = true },
                            onOpenSettings = {
                                closeDrawer()
                                route = Route.SETTINGS
                            },
                            /*
                             * 下拉即同步。指示器直接读同步自己的状态：同步还在跑时
                             * 再下拉也不会叠第二次（SyncManager 用 Mutex 拦住），
                             * 于是"转圈"与"真的在同步"始终是同一件事。
                             */
                            onRefresh = { container.syncManager.startSync() },
                            refreshing = syncState.running,
                            onOpenVault = {
                                closeDrawer()
                                route = Route.VAULT
                            },
                            onHide = { hideTarget = it },
                        )
                    }
                }
            }
        },
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            /*
             * 底层内容：对话页 / 设置页。
             *
             * 页面切换统一走 screenTransform（ui/common/Motion.kt）。
             * SaveableStateHolder 保住各页自己的滚动位置 —— 页面离开组合后
             * `rememberSaveable` 的存档会一并丢掉，于是"从设置返回对话就得重新滚到底"。
             * 存档本来就是导航组件该管的事，我们不引导航组件，就得自己接上。
             */
            val pageStates = rememberSaveableStateHolder()

            /*
             * 共享元素转场。
             *
             * `SharedTransitionLayout` 提供"同一个元素在两个页面之间连续移动"的能力：
             * 页面切换时，两边的同名元素不是各自退场/入场，而是**同一块内容被搬运过去**。
             *
             * 这里共享的是**页面标题**：从对话页进设置页时，聊天标题那一行会被
             * 直接搬到设置页标题的位置上，而不是"旧的滑走、新的滑进来"。
             * 这是 June 那种"M3 大标题"观感的来源 —— 标题是页面的锚，它连续，
             * 整次切换就连续。
             *
             * ⚠️ 共享元素必须落在 `AnimatedContent` 的可见性范围内（`AnimatedVisibilityScope`），
             * 否则它不知道该跟哪一次转场对齐 —— 所以修饰符是在 content lambda 里现算的。
             */
            SharedTransitionLayout(modifier = Modifier.fillMaxSize()) {
                val sharedScope = this
                AnimatedContent(
                targetState = route,
                transitionSpec = {
                    screenTransform(forward = targetState.depth > initialState.depth)
                },
                label = "route",
            ) { target ->
                pageStates.SaveableStateProvider(target) {
                    // 标题的共享元素修饰符：两个页面用**同一个 key**，才配得上对
                    val titleShared = with(sharedScope) {
                        Modifier.sharedBounds(
                            rememberSharedContentState(key = "page-title"),
                            this@AnimatedContent,
                        )
                    }
                    when (target) {
                        Route.CHAT -> ChatScreen(
                            vm = chatViewModel,
                            titleModifier = titleShared,
                            onOpenDrawer = { scope.launch { drawerState.open() } },
                            onNewConversation = {
                                readingSearchResult = false
                                selectedSearchResultKey = null
                                searchMode = false
                                historyViewModel.updateQuery("")
                                chatViewModel.newConversation()
                            },
                        )

                        Route.VAULT -> VaultScreen(
                            stored = storedSettings,
                            conversations = vaultConversations,
                            onBack = { route = Route.CHAT },
                            onOpenConversation = { id ->
                                route = Route.CHAT
                                chatViewModel.openConversation(id)
                            },
                            onVerifyPin = { pin -> container.settingsStore.verifyVaultPin(pin) },
                            onSetPin = { pin -> container.settingsStore.setVaultPin(pin) },
                            onVerifyAnswer = { answer ->
                                container.settingsStore.verifyVaultAnswer(answer)
                            },
                        )

                        Route.SETTINGS -> SettingsScreen(
                            onBack = { route = Route.CHAT },
                            titleModifier = titleShared,
                        )
                    }
                }
                }
            }

            /*
             * 抽屉遮罩 —— 显式画，不依赖 Material 内置 scrim。
             *
             * 内置 scrim 在本项目的组合下（自定义抽屉宽度 + 搜索态撑满）表现不稳定，
             * 用户反馈"遮罩只在点按钮时闪一下"。这里自己铺一层：抽屉一旦开始
             * 打开/拖动就淡入，点遮罩即关抽屉，行为与官方一致。
             */
            val scrim = LocalChatColors.current.scrim
            val drawerShown by remember(drawerState) {
                derivedStateOf { drawerState.targetValue != DrawerValue.Closed }
            }
            AnimatedVisibility(
                visible = drawerShown,
                enter = fadeIn(tween(MotionDurationMs, easing = MotionEasing)),
                exit = fadeOut(tween(MotionDurationMs, easing = MotionEasing)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(scrim)
                        .pointerInput(Unit) {
                            detectTapGestures { closeDrawer() }
                        },
                )
            }
        }
    }

    // ── 弹窗 ─────────────────────────────────────────────

    renameTarget?.let { target ->
        AppTextInputDialog(
            title = stringResource(R.string.hist_rename_title),
            initial = target.title,
            onDismiss = { renameTarget = null },
            onConfirm = { value ->
                historyViewModel.rename(target.id, value)
                renameTarget = null
            },
        )
    }

    hideTarget?.let { target ->
        AppConfirmDialog(
            title = stringResource(R.string.vault_hide_title),
            message = stringResource(
                R.string.vault_hide_body,
                target.title.ifBlank { stringResource(R.string.conversation_default_title) },
            ),
            confirmText = stringResource(R.string.vault_hide_action),
            onDismiss = { hideTarget = null },
            onConfirm = {
                val id = target.id
                hideTarget = null
                // 藏起来的正是当前会话 → 先回空态，否则对话页会挂着一条从列表里消失的会话
                if (chatViewModel.currentConversationId == id) chatViewModel.newConversation()
                vaultCoroutine.launch { container.chatRepository.setConversationHidden(id, true) }
            },
        )
    }

    deleteTarget?.let { target ->
        // 每次打开都回到"勾选"：上一次的取消不该成为下一次的默认
        LaunchedEffect(target.id) { deleteFromCloud = true }

        AppConfirmDialog(
            title = stringResource(R.string.hist_delete_title),
            message = stringResource(R.string.hist_delete_body),
            confirmText = stringResource(R.string.hist_delete_confirm),
            destructive = true,
            extraContent = if (storedSettings.syncConfigured) {
                { CloudDeleteCheckbox(deleteFromCloud) { deleteFromCloud = it } }
            } else {
                null
            },
            onDismiss = { deleteTarget = null },
            onConfirm = {
                // 删的正是当前正在看的会话 → 立刻回到空态，
                // 否则对话页还挂着一个已经不存在的会话
                if (chatViewModel.currentConversationId == target.id) {
                    chatViewModel.newConversation()
                }
                historyViewModel.delete(target.id)
                /*
                 * 云端删除走后台：它是网络操作，不该让"删除"这个动作等它。
                 * 失败也只是下次同步又出现（见 deleteRemoteConversations 的说明）。
                 */
                if (storedSettings.syncConfigured && deleteFromCloud) {
                    vaultCoroutine.launch {
                        container.syncManager.deleteRemoteConversations(setOf(target.id))
                    }
                }
                deleteTarget = null
            },
        )
    }

    if (confirmBatchDelete) {
        val count = historyViewModel.selectedIds.size
        // 每次打开都回到"勾选"：上一次的取消不该成为下一次的默认
        LaunchedEffect(Unit) { deleteFromCloud = true }
        AppConfirmDialog(
            title = stringResource(R.string.hist_delete_selected_title, count),
            message = stringResource(R.string.hist_delete_selected_body),
            confirmText = stringResource(R.string.action_delete),
            destructive = true,
            extraContent = if (storedSettings.syncConfigured) {
                { CloudDeleteCheckbox(deleteFromCloud) { deleteFromCloud = it } }
            } else {
                null
            },
            onDismiss = { confirmBatchDelete = false },
            onConfirm = {
                // deleteSelected() 会清空选中集，先留下要删的 id
                val ids = historyViewModel.selectedIds.toList()
                // 当前会话也在被删之列 → 同样立刻回空态
                if (chatViewModel.currentConversationId in ids) {
                    chatViewModel.newConversation()
                }
                historyViewModel.deleteSelected()
                // 与单条删除保持一致：否则下次同步会把这批会话从云端拉回来
                if (storedSettings.syncConfigured && deleteFromCloud) {
                    vaultCoroutine.launch {
                        container.syncManager.deleteRemoteConversations(ids.toSet())
                    }
                }
                confirmBatchDelete = false
            },
        )
    }
}

/*
 * 单条删除与批量删除共用的「同时删除云端记录」勾选框。
 * 只给配了同步的用户看：没配 WebDAV 的人看到"云端记录"只会困惑。
 */
@Composable
private fun CloudDeleteCheckbox(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = onCheckedChange,
        )
        Text(
            text = stringResource(R.string.hist_delete_cloud),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 4.dp),
        )
    }
}
