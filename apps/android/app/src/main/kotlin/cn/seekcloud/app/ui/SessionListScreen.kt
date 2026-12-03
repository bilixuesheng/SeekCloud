package cn.seekcloud.app.ui

import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.rememberDrawerState
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.selected
import cn.seekcloud.app.sessions.PullRequestRef
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.Dp
import cn.seekcloud.app.settings.ModelsViewModel
import cn.seekcloud.app.settings.GitHubDataViewModel
import cn.seekcloud.app.settings.AccountViewModel
import cn.seekcloud.app.settings.AppPreferences
import cn.seekcloud.app.settings.SettingsViewModel
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.material3.VerticalDivider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import cn.seekcloud.app.sessions.awaitingInput
import android.os.Build
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import kotlinx.coroutines.launch
import android.text.format.DateUtils
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cn.seekcloud.app.R
import cn.seekcloud.app.net.SavedServer
import cn.seekcloud.app.sessions.NewSessionViewModel
import cn.seekcloud.app.sessions.SessionGroup
import cn.seekcloud.app.sessions.SessionListState
import cn.seekcloud.app.sessions.SessionListViewModel
import cn.seekcloud.app.sessions.SessionViewModel
import cn.seekcloud.app.sessions.SessionRepo
import cn.seekcloud.app.sessions.SessionSummary
import cn.seekcloud.app.sessions.StatusMark
import cn.seekcloud.app.sessions.sections
import cn.seekcloud.app.sessions.statusMark
import java.time.Instant

/**
 * 登录以后的页面（#221，照 Claude 的 App 和网页的手机版）：打开就是新会话页，会话列表在侧栏里。
 * 手机上侧栏占满屏幕，点左上角的按钮或从屏幕左边缘往右滑打开，往左滑、返回键、点了会话收回；
 * 宽屏（840dp 以上）时侧栏常驻在左边。底部的玻璃标签栏只有新会话、设置两项。App 在前台时连着主站的事件流。
 */
@Composable
fun SessionListRoute(
    server: SavedServer,
    nickname: String?,
    viewModel: SessionListViewModel,
    newSession: @Composable () -> NewSessionViewModel,
    sessionPage: @Composable (shortId: String) -> SessionViewModel,
    settings: @Composable () -> SettingsViewModel,
    account: @Composable () -> AccountViewModel,
    githubData: @Composable () -> GitHubDataViewModel,
    models: @Composable () -> ModelsViewModel,
    preferences: AppPreferences,
    onSwitchServer: () -> Unit,
    onSignOut: () -> Unit,
) {
    // 底栏的两项：新会话、设置；会话页盖在上面，按返回回到新会话页（转屏不丢）
    var tab by rememberSaveable { mutableIntStateOf(TAB_NEW) }
    var openId by rememberSaveable { mutableStateOf<String?>(null) }
    LifecycleStartEffect(viewModel) {
        viewModel.start()
        onStopOrDispose { viewModel.stop() }
    }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val connected by viewModel.connected.collectAsStateWithLifecycle()
    val refreshing by viewModel.refreshing.collectAsStateWithLifecycle()
    val menu by viewModel.menu.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val copied = stringResource(R.string.session_link_copied)
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val closeDrawer = { scope.launch { drawer.close() }; Unit }
    val openSession = { s: SessionSummary ->
        openId = s.shortId
        closeDrawer()
    }
    val waiting = awaitingInput(state.sessions)
    // 宽屏（平板、大屏手机横过来、折叠屏展开）：侧栏常驻在左边（照网页宽屏的布局）
    val wide = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() } >= 840.dp
    // 宽屏时侧栏一直在，左上角不放打开侧栏的按钮
    val openSidebar: (() -> Unit)? = if (wide) null else ({ scope.launch { drawer.open() }; Unit })
    // 内容能滚到底栏下面，最后一行不被挡住
    val barInset = TAB_BAR_HEIGHT + TAB_BAR_MARGIN * 2
    val newSessionPage = @Composable {
        NewSessionRoute(
            origin = server.origin,
            viewModel = newSession(),
            nickname = nickname,
            waiting = waiting,
            onOpen = openSession,
            // 发起以后直接进会话页
            onCreated = openSession,
            onBack = null,
            onSidebar = openSidebar,
            bottomInset = barInset,
        )
    }
    val sessionPageFor = @Composable { shortId: String ->
        SessionRoute(
            listed = state.sessions.firstOrNull { it.shortId == shortId },
            viewModel = sessionPage(shortId),
            onBack = { openId = null },
            onMenu = { viewModel.openMenu(shortId) },
            onSidebar = openSidebar,
        )
    }
    val open = openId
    // 开着的会话在列表里出现过、又不在了（在菜单里或者别处删掉了）：回到新会话页
    var seen by remember(open) { mutableStateOf(false) }
    val present = open != null && state.sessions.any { it.shortId == open }
    LaunchedEffect(open, present) {
        if (present) seen = true else if (seen) openId = null
    }
    val sidebar = @Composable { modifier: Modifier ->
        SessionSidebar(
            server = server,
            nickname = nickname,
            state = state,
            connected = connected,
            refreshing = refreshing,
            selected = open,
            onRefresh = viewModel::refresh,
            onOpen = openSession,
            onNewSession = {
                openId = null
                tab = TAB_NEW
                closeDrawer()
            },
            onSettings = {
                openId = null
                tab = TAB_SETTINGS
                closeDrawer()
            },
            onMenu = { viewModel.openMenu(it.shortId) },
            onSwitchServer = onSwitchServer,
            onSignOut = onSignOut,
            snackbar = snackbar,
            modifier = modifier,
        )
    }
    // 液态玻璃的底栏（#178）：下面的内容画进 backdrop，底栏从它取像素做折射和模糊
    val glass by preferences.glass.collectAsStateWithLifecycle()
    val powerSave = rememberPowerSave()
    val canLiquid = Build.VERSION.SDK_INT >= 33 && !powerSave
    val slow = rememberSlowRendering(enabled = canLiquid)
    val render = chooseGlassRender(Build.VERSION.SDK_INT, powerSave, slow, preferences.forcedRender)
    val backdrop = rememberLayerBackdrop()
    // 往下滚时收起，往上滚时出现（照 Claude 的 App）；键盘弹出、菜单打开时也收起
    var scrolledAway by remember { mutableStateOf(false) }
    val hideOnScroll = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (available.y < -8f) scrolledAway = true
                if (available.y > 8f) scrolledAway = false
                return Offset.Zero
            }
        }
    }
    val imeOpen = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val barShown = !scrolledAway && !imeOpen && menu == null
    LaunchedEffect(tab) { scrolledAway = false }
    val animationsOff = rememberAnimationsOff()
    val barOffset by animateFloatAsState(
        if (barShown) 0f else 1f,
        if (animationsOff) tween(0) else tween(220),
        label = "tab-bar-offset",
    )
    val tabs = listOf(
        TabItem(stringResource(R.string.sidebar_new_session), R.drawable.ic_edit_square, R.drawable.ic_edit_square_filled),
        TabItem(stringResource(R.string.tabs_settings), R.drawable.ic_settings, R.drawable.ic_settings_filled),
    )
    val settingsPage = @Composable {
        SettingsRoute(
            server = server,
            viewModel = settings(),
            account = account(),
            githubData = githubData(),
            models = models(),
            preferences = preferences,
            render = render,
            onSwitchServer = onSwitchServer,
            onSignOut = onSignOut,
            bottomInset = barInset,
        )
    }
    val bar = @Composable { modifier: Modifier ->
        GlassTabBar(
            backdrop = backdrop,
            tabs = tabs,
            selected = tab,
            onSelect = { index ->
                tab = index
                openId = null
            },
            style = glass,
            render = render,
            modifier = modifier
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = TAB_BAR_MARGIN)
                .graphicsLayer {
                    translationY = barOffset * (size.height + TAB_BAR_MARGIN.toPx() * 2 + 48.dp.toPx())
                    alpha = 1f - barOffset
                },
        )
    }
    // 新会话页或设置，底栏浮在上面；进会话页时底栏收起（会话页有自己的输入框）
    val content = @Composable {
        if (open != null) {
            sessionPageFor(open)
        } else {
            Box(Modifier.fillMaxSize().nestedScroll(hideOnScroll)) {
                Box(Modifier.fillMaxSize().layerBackdrop(backdrop)) {
                    if (tab == TAB_SETTINGS) settingsPage() else newSessionPage()
                }
                bar(Modifier.align(Alignment.BottomCenter))
            }
        }
    }
    if (wide) {
        Row(Modifier.fillMaxSize()) {
            sidebar(Modifier.width(360.dp).fillMaxHeight())
            VerticalDivider()
            Box(Modifier.weight(1f).fillMaxHeight()) { content() }
        }
    } else {
        // 设置页按返回回到新会话页
        if (tab != TAB_NEW && open == null) BackHandler { tab = TAB_NEW }
        ModalNavigationDrawer(
            drawerState = drawer,
            // 关着的时候不让整个页面的横滑打开侧栏（会和代码块、表格的横着滚抢），只认左边缘（EdgeSwipe）
            gesturesEnabled = drawer.isOpen,
            drawerContent = {
                // 收着的侧栏不在读屏和界面测试里出现（它只是挪到了屏幕外面）
                val hidden = drawer.currentValue == DrawerValue.Closed && drawer.targetValue == DrawerValue.Closed
                sidebar(Modifier.fillMaxSize().then(if (hidden) Modifier.clearAndSetSemantics {} else Modifier))
            },
        ) {
            Box(Modifier.fillMaxSize()) {
                content()
                if (!drawer.isOpen) EdgeSwipe(Modifier.align(Alignment.CenterStart)) { scope.launch { drawer.open() } }
            }
        }
        // 侧栏开着时返回键先收侧栏（后登记的先收到返回键）
        BackHandler(enabled = drawer.isOpen) { closeDrawer() }
    }
    val sheet = menu
    val session = sheet?.let { m -> state.sessions.firstOrNull { it.shortId == m.shortId } }
    if (sheet != null && session != null) {
        SessionMenuSheet(
            origin = server.origin,
            session = session,
            groups = state.groups,
            menu = sheet,
            onPage = viewModel::showPage,
            onPerform = viewModel::perform,
            onCopied = {
                viewModel.closeMenu()
                // 安卓 13 以上系统自己会提示复制了什么，不再重复
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) scope.launch { snackbar.showSnackbar(copied) }
            },
            onDismiss = viewModel::closeMenu,
        )
    }
}

/**
 * 屏幕左边缘的一条：往右滑打开侧栏。只认边缘，页面里横着滚的内容（代码块、表格）不受影响。
 * 手势导航的系统返回也是从边缘滑，中间一段（系统最多让出 200dp）让给侧栏。
 */
@Composable
private fun EdgeSwipe(modifier: Modifier, onOpen: () -> Unit) {
    val density = LocalDensity.current
    Box(
        modifier
            .fillMaxHeight()
            .width(20.dp)
            .systemGestureExclusion { coords ->
                val h = coords.size.height.toFloat()
                val half = with(density) { 100.dp.toPx() }
                Rect(0f, (h / 2 - half).coerceAtLeast(0f), coords.size.width.toFloat(), (h / 2 + half).coerceAtMost(h))
            }
            .pointerInput(Unit) {
                var total = 0f
                detectHorizontalDragGestures(
                    onDragStart = { total = 0f },
                    onHorizontalDrag = { change, amount ->
                        total += amount
                        if (total > 32.dp.toPx()) {
                            change.consume()
                            total = Float.NEGATIVE_INFINITY
                            onOpen()
                        }
                    },
                )
            },
    )
}

/**
 * 侧栏（照网页的侧栏）：顶上是"新会话"和搜索，中间是置顶、分组、最近、已归档，底部是账户（点了是设置、换服务器、退出登录）。
 * [selected] 是开着的会话：那一行高亮，不显示"有新内容"。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SessionSidebar(
    server: SavedServer,
    nickname: String?,
    state: SessionListState,
    connected: Boolean,
    refreshing: Boolean,
    selected: String?,
    onRefresh: () -> Unit,
    onOpen: (SessionSummary) -> Unit,
    onMenu: (SessionSummary) -> Unit,
    onNewSession: () -> Unit,
    onSettings: () -> Unit,
    onSwitchServer: () -> Unit,
    onSignOut: () -> Unit,
    modifier: Modifier = Modifier,
    snackbar: SnackbarHostState = remember { SnackbarHostState() },
) {
    var query by rememberSaveable { mutableStateOf("") }
    var searching by rememberSaveable { mutableStateOf(false) }
    var archivedOpen by rememberSaveable { mutableStateOf(false) }
    var confirmSignOut by rememberSaveable { mutableStateOf(false) }
    val host = server.address?.host ?: server.origin

    Scaffold(
        modifier = modifier.testTag(SIDEBAR_TAG),
        snackbarHost = { SnackbarHost(snackbar) },
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        bottomBar = {
            AccountRow(
                nickname = nickname,
                host = host,
                onSettings = onSettings,
                onSwitchServer = onSwitchServer,
                onSignOut = { confirmSignOut = true },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 4.dp, top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.sidebar_label),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f).semantics { heading() },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                IconButton(onClick = {
                    searching = !searching
                    if (!searching) query = ""
                }) {
                    Icon(
                        painterResource(if (searching) R.drawable.ic_close else R.drawable.ic_search),
                        contentDescription = stringResource(
                            if (searching) R.string.sessions_clear_search else R.string.sidebar_search,
                        ),
                    )
                }
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onNewSession)
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(painterResource(R.drawable.ic_edit_square), contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(12.dp))
                Text(stringResource(R.string.sidebar_new_session), style = MaterialTheme.typography.bodyLarge)
            }
            AnimatedVisibility(visible = !connected) {
                Text(
                    stringResource(R.string.sessions_offline),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .padding(vertical = 6.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            AnimatedVisibility(visible = searching) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text(stringResource(R.string.sidebar_search)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            PullToRefreshBox(isRefreshing = refreshing, onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) {
                when {
                    !state.loaded -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                    else -> SessionSections(state, query, archivedOpen, { archivedOpen = !archivedOpen }, selected, onOpen, onMenu)
                }
            }
        }
    }

    if (confirmSignOut) {
        ConfirmDialog(
            title = stringResource(R.string.sign_out_title),
            body = stringResource(R.string.sign_out_body, host),
            confirm = stringResource(R.string.sign_out),
            onConfirm = {
                confirmSignOut = false
                onSignOut()
            },
            onDismiss = { confirmSignOut = false },
        )
    }
}

/** 侧栏底部的账户（照网页）：昵称和主站；点了是设置、换服务器、退出登录。 */
@Composable
private fun AccountRow(
    nickname: String?,
    host: String,
    onSettings: () -> Unit,
    onSwitchServer: () -> Unit,
    onSignOut: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val name = nickname?.takeIf { it.isNotBlank() } ?: stringResource(R.string.account_admin)
    val label = stringResource(R.string.drawer_account_menu)
    Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
        HorizontalDivider()
        Box {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable(onClickLabel = label) { open = true }
                    .semantics { contentDescription = label }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(32.dp).background(MaterialTheme.colorScheme.primary, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        name.take(1).uppercase(),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        host,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(
                    painterResource(R.drawable.ic_expand_less),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.tabs_settings)) },
                    leadingIcon = { Icon(painterResource(R.drawable.ic_settings), contentDescription = null) },
                    onClick = {
                        open = false
                        onSettings()
                    },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.switch_server)) },
                    leadingIcon = { Icon(painterResource(R.drawable.ic_dns), contentDescription = null) },
                    onClick = {
                        open = false
                        onSwitchServer()
                    },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.sign_out)) },
                    leadingIcon = { Icon(painterResource(R.drawable.ic_logout), contentDescription = null) },
                    onClick = {
                        open = false
                        onSignOut()
                    },
                )
            }
        }
    }
}

@Composable
private fun SessionSections(
    state: SessionListState,
    query: String,
    archivedOpen: Boolean,
    onToggleArchived: () -> Unit,
    selected: String?,
    onOpen: (SessionSummary) -> Unit,
    onMenu: (SessionSummary) -> Unit,
) {
    val padding = PaddingValues(bottom = 8.dp)
    val row: @Composable (SessionSummary) -> Unit = { SessionRow(it, now(state), it.shortId == selected, onOpen, onMenu) }
    val s = sections(state.sessions, state.groups, query)
    val empty = s.pinned.isEmpty() && s.recent.isEmpty() && s.archived.isEmpty() && s.groups.all { it.second.isEmpty() }
    if (empty) {
        // 下拉刷新要有能滚动的内容才拉得动
        LazyColumn(Modifier.fillMaxSize(), contentPadding = padding) {
            item { EmptyList(if (query.isBlank()) R.string.session_list_empty else R.string.session_list_no_match) }
        }
        return
    }
    val pinned = stringResource(R.string.sidebar_pinned)
    val recent = stringResource(R.string.sidebar_recent)
    val archived = stringResource(R.string.sidebar_archived)
    LazyColumn(Modifier.fillMaxSize(), contentPadding = padding) {
        section("pinned", pinned, s.pinned, row)
        for ((group, sessions) in s.groups) section("group:${group.id}", group.name, sessions, row, showEmpty = true)
        section("recent", if (query.isBlank()) recent else null, s.recent, row)
        if (s.archived.isNotEmpty()) {
            item(key = "archived") {
                SectionHeader(
                    archived,
                    expanded = archivedOpen,
                    onToggle = onToggleArchived,
                )
            }
            if (archivedOpen) items(s.archived, key = { "archived:${it.shortId}" }) { row(it) }
        }
    }
}

private fun LazyListScope.section(
    key: String,
    title: String?,
    sessions: List<SessionSummary>,
    row: @Composable (SessionSummary) -> Unit,
    showEmpty: Boolean = false,
) {
    if (sessions.isEmpty() && !showEmpty) return
    if (title != null) item(key = "header:$key") { SectionHeader(title) }
    if (sessions.isEmpty()) {
        item(key = "empty:$key") {
            Text(
                stringResource(R.string.sidebar_group_empty),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
        }
    }
    items(sessions, key = { "$key:${it.shortId}" }) { row(it) }
}

@Composable
private fun SectionHeader(title: String, expanded: Boolean? = null, onToggle: (() -> Unit)? = null) {
    val toggle = stringResource(if (expanded == true) R.string.sessions_collapse else R.string.sessions_expand)
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (onToggle != null) Modifier.clickable(onClick = onToggle) else Modifier)
            .padding(start = 20.dp, end = 12.dp, top = 16.dp, bottom = 4.dp)
            .semantics {
                heading()
                if (expanded != null) stateDescription = toggle
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (expanded != null) {
            Icon(
                painterResource(if (expanded) R.drawable.ic_expand_less else R.drawable.ic_expand_more),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** 列表里"多久以前"按哪个时间算：列表变了就重新取一次。 */
@Composable
private fun now(state: SessionListState): Long = remember(state) { System.currentTimeMillis() }

/**
 * 一个会话一行（照网页侧栏的一行）：标题（普通文字，不当 Markdown）、PR 的标记、状态标记，第二行是主仓库、多久以前，
 * 右边是"⋯"。长按也打开菜单（照 Claude 的 App）。开着的那个会话高亮，不显示"有新内容"。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SessionRow(
    session: SessionSummary,
    now: Long,
    selected: Boolean,
    onOpen: (SessionSummary) -> Unit,
    onMenu: (SessionSummary) -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
            .semantics { this.selected = selected }
            .combinedClickable(
                onClick = { onOpen(session) },
                onLongClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    onMenu(session)
                },
            )
            .padding(start = 12.dp, end = 0.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    session.title,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                session.repos.firstOrNull()?.pullRequest?.let { pr ->
                    Spacer(Modifier.width(6.dp))
                    PullRequestMark(pr)
                }
            }
            val meta = listOfNotNull(session.repos.firstOrNull()?.fullName, relativeTime(session.updatedAt, now))
            if (meta.isNotEmpty()) {
                Text(
                    meta.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        // 开着的会话不显示"有新内容"（打开就算看过了）
        StatusMarkView(statusMark(session).takeUnless { selected && it == StatusMark.Unread })
        IconButton(onClick = { onMenu(session) }) {
            Icon(
                painterResource(R.drawable.ic_more_vert),
                contentDescription = stringResource(R.string.session_list_options, session.title),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** "3 分钟前"这类，跟着系统语言（安卓自带的）。读不懂的时间不写。 */
private fun relativeTime(iso: String, now: Long): String? = runCatching {
    val time = Instant.parse(iso).toEpochMilli()
    DateUtils.getRelativeTimeSpanString(time, now, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE)
        .toString()
}.getOrNull()

/** 状态标记（照网页）：运行中是一明一暗呼吸的灰点，失败是警告三角，等你输入是强调色的圆圈里一个点，有新内容是蓝点。 */
@Composable
private fun StatusMarkView(mark: StatusMark?) {
    if (mark == null) return
    val label = stringResource(
        when (mark) {
            StatusMark.Failed -> R.string.status_failed
            StatusMark.Running -> R.string.status_running
            StatusMark.Awaiting -> R.string.status_awaiting_input
            StatusMark.Unread -> R.string.status_unread
        },
    )
    val modifier = Modifier.size(20.dp).semantics { contentDescription = label }
    val primary = MaterialTheme.colorScheme.primary
    when (mark) {
        StatusMark.Failed -> Icon(
            painterResource(R.drawable.ic_warning),
            contentDescription = label,
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier.size(20.dp),
        )
        StatusMark.Running -> {
            val pulse by rememberInfiniteTransition(label = "pulse").animateFloat(
                initialValue = 0.35f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(tween(650), RepeatMode.Reverse),
                label = "alpha",
            )
            val gray = MaterialTheme.colorScheme.onSurfaceVariant
            Canvas(modifier) { drawCircle(gray.copy(alpha = pulse), radius = 4.dp.toPx()) }
        }
        StatusMark.Awaiting -> Canvas(modifier) {
            drawCircle(primary, radius = 6.dp.toPx(), style = Stroke(width = 1.5.dp.toPx()))
            drawCircle(primary, radius = 2.5.dp.toPx())
        }
        StatusMark.Unread -> Canvas(modifier) { drawCircle(primary, radius = 4.dp.toPx()) }
    }
}

/** PR 的标记（照网页的 PullRequestBadge）：按状态上色，读屏读"PR #12 已合并"这样的话。 */
@Composable
private fun PullRequestMark(pr: PullRequestRef) {
    val color = when (pr.state) {
        "open" -> Color(0xFF1A7F37)
        "merged" -> Color(0xFF8250DF)
        "closed" -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Icon(
        painterResource(R.drawable.ic_merge),
        contentDescription = pullRequestText(pr),
        tint = color,
        modifier = Modifier.size(16.dp),
    )
}

@Composable
private fun EmptyList(text: Int) {
    Column(
        Modifier.fillMaxWidth().padding(top = 96.dp, start = 32.dp, end = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Image(painterResource(R.drawable.whale), contentDescription = null, modifier = Modifier.size(72.dp))
        Spacer(Modifier.height(16.dp))
        Text(
            stringResource(text),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 320.dp),
        )
    }
}

@Preview
@Composable
private fun SessionListPreview() {
    fun s(id: String, title: String, status: String, pinned: Boolean = false, detail: String? = null, unread: Boolean = false) =
        SessionSummary(
            shortId = id, title = title, status = status, detail = detail, repos = listOf(SessionRepo("acme/web")),
            pinnedAt = if (pinned) "2026-11-24T00:00:00Z" else null, unread = unread,
            createdAt = "2026-11-24T00:00:00Z", updatedAt = "2026-11-24T00:00:00Z",
        )
    val state = SessionListState(
        sessions = listOf(
            s("a", "修复登录页的样式", "running", pinned = true),
            s("b", "Add dark mode", "waiting", detail = "awaiting_input"),
            s("c", "升级依赖", "failed"),
            s("d", "写 README", "dormant", unread = true),
        ),
        groups = listOf(SessionGroup("g", "Backend", 1.0)),
        loaded = true,
    )
    SeekCloudTheme {
        SessionSidebar(
            SavedServer("p", "https://seekcloud.example.com"), "Ada", state, false, false, "b",
            {}, {}, {}, {}, {}, {}, {},
        )
    }
}

/** 侧栏的测试标签（界面测试分清侧栏里的"新会话"和底栏的）。 */
const val SIDEBAR_TAG = "sidebar"

private const val TAB_NEW = 0
private const val TAB_SETTINGS = 1
