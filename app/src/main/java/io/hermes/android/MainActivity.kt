package io.hermes.android

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import android.text.format.Formatter
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.hermes.android.core.*
import io.hermes.android.runtime.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.File

class MainActivity : LocalizedActivity() {
    private var requestedPage by mutableStateOf<ManagerPage?>(null)
    // 打开 App 自动激活通知栏：先申请 POST_NOTIFICATIONS，拿到结果后再发 reconcile。
    // Composable 内的 permission launcher 只服务于用户点按钮路径，onStart 用不到，故单独注册。
    private val startupNotificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        // 用户刚授予通知权限时服务可能已在运行（此前通知被系统抑制），补发一次让 onStartCommand 重建通知。
        if (granted) RuntimeService.command(this, "reconcile")
    }
    private fun startRuntimeForForeground() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            startupNotificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        RuntimeService.command(this, "reconcile")
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedPage = ManagerPage.entries.firstOrNull { it.name == intent.getStringExtra("openPage") }
        enableEdgeToEdge()
        setContent { ManagerTheme { Surface(Modifier.fillMaxSize()) { HermesFirstLaunchGuide { ManagerScreen() } } } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        requestedPage = ManagerPage.entries.firstOrNull { it.name == intent.getStringExtra("openPage") }
    }

    override fun onStart() {
        super.onStart()
        // 打开 App 第一件事就拉起 RuntimeService 激活通知栏：绝不能排在 operationLock 之后，
        // 否则服务正持锁执行长操作时，reconcile 会一直排队，通知永远激活不了。
        // startForegroundService + reconcile 幂等；reconcile 只按 desired_* 对齐，不碰网关。
        startRuntimeForForeground()
        lifecycleScope.launch {
            RuntimeStore.operationLock.withLock { RuntimeStore.refreshInstallation(this@MainActivity) }
            // Hermes PRoot 修复：对齐 gateway control socket 的 peer uid 判定，否则终端/gateway
            // 命令报 "Gateway inaccessible: unsafe_control_peer"。幂等，Hermes 更新后自动重打。
            if (RuntimeStore.state.value.hermesConfigured) {
                withContext(Dispatchers.IO) { runCatching { HermesPeerFix.patch(this@MainActivity) } }
            }
            // Hermes 网关：实际探测进程（App 重启后内存句柄会丢失，不能只看 active）。
            // 只有期望运行且确实没探测到网关进程时才自动恢复，避免重复拉起。
            if (HermesGateway.desired(this@MainActivity) && RuntimeStore.state.value.hermesConfigured) {
                val actuallyRunning = withContext(Dispatchers.IO) { HermesGateway.probeState(this@MainActivity) }
                if (!actuallyRunning) {
                    withContext(Dispatchers.IO) { runCatching { HermesGateway.start(this@MainActivity) } }
                } else HermesGateway.refresh(this@MainActivity)
            } else HermesGateway.refresh(this@MainActivity)
            // 设备访问开关：若之前开着，App 重启后自动恢复（用户明确要求继承状态）。
            if (io.hermes.android.device.DeviceBridgeService.savedEnabled(this@MainActivity)) {
                runCatching { io.hermes.android.device.DeviceBridgeService.setEnabled(this@MainActivity, true) }
            }
        }
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable private fun ManagerScreen() {
        val state by RuntimeStore.state.collectAsStateWithLifecycle()
        val gatewayState by HermesGateway.state.collectAsStateWithLifecycle()
        val hermesUpdate by HermesUpdater.state.collectAsStateWithLifecycle()
        val networkFlow = remember { NetworkConnectivity.observe(applicationContext) }
        // 覆盖安装后首启向导会跳过（rootfs/hermes 已就绪），在此补一次幂等骨架铺设：
        // 数据绝不覆盖，程序文件随 App 版本同步。失败不影响主界面。
        LaunchedEffect(Unit) {
            withContext(Dispatchers.IO) {
                runCatching { MnemoInstaller.install(this@MainActivity) }
            }
        }
        val network by networkFlow.collectAsStateWithLifecycle(NetworkSnapshot())
        val requestedLog = LogCategory.entries.firstOrNull { it.name == intent.getStringExtra("openLogService") }
        val requestedService = ServiceId.entries.firstOrNull { it.name == (requestedLog?.name ?: intent.getStringExtra("openService")) }
        var page by rememberSaveable { mutableStateOf(if (requestedLog != null && requestedService == null) ManagerPage.SETTINGS else ManagerPage.HOME) }
        var selectedService by rememberSaveable { mutableStateOf(requestedService) }
        var serviceRoute by rememberSaveable { mutableStateOf(ServiceRoute.STATUS) }
        var settingsRoute by rememberSaveable { mutableStateOf(if (requestedLog != null && requestedService == null) SettingsRoute.DIAGNOSTICS else SettingsRoute.ROOT) }
        // 词表设置全屏页：打开时隐藏 Scaffold 顶栏/底栏，页面自身提供返回与底部栏
        var showTaxonomy by remember { mutableStateOf(false) }
        var logViewerVisible by rememberSaveable { mutableStateOf(requestedLog != null) }
        var logService by rememberSaveable { mutableStateOf(requestedLog ?: LogCategory.MANAGER) }
        LaunchedEffect(requestedPage) {
            requestedPage?.let {
                page = it; selectedService = null; logViewerVisible = false; settingsRoute = SettingsRoute.ROOT
                requestedPage = null
            }
        }
        var logText by remember { mutableStateOf("") }
        var logPaused by rememberSaveable { mutableStateOf(false) }
        var exportCategory by rememberSaveable { mutableStateOf<LogCategory?>(null) }
        var showVersions by rememberSaveable { mutableStateOf(false) }
        var message by remember { mutableStateOf<Pair<String, String>?>(null) }
        /** 网页端前端 bundle 缺失或过期时的确认提示（标题、正文）。 */
        var webappBuildPrompt by remember { mutableStateOf<Pair<String, String>?>(null) }
        var webappBuilding by remember { mutableStateOf(false) }
        var shownProblem by remember { mutableStateOf<OperationProblem?>(null) }
        fun showNotice(title: String, text: String) {
            if (state.error != null && text == state.error) {
                message = null
                shownProblem = state.currentProblem() ?: OperationProblem.failed("unknown", state.phase, text)
            } else message = title to text
        }
        var backgroundGuide by rememberSaveable { mutableStateOf<BackgroundTopic?>(null) }
        var showEnvironmentCheck by rememberSaveable { mutableStateOf(false) }
        var showBackups by remember { mutableStateOf(false) }
        var showDataRetention by rememberSaveable { mutableStateOf(false) }
        var officialBackups by remember { mutableStateOf<List<OfficialBackup.BackupFile>>(emptyList()) }
        // 进入设置即加载官方备份数，让「备份管理(N)」计数随实际备份更新。
        LaunchedEffect(Unit) {
            officialBackups = withContext(Dispatchers.IO) { OfficialBackup.list(this@MainActivity) }
        }
        var backupBusy by remember { mutableStateOf(false) }
        var backupMessage by remember { mutableStateOf<String?>(null) }
        var restoreBackup by remember { mutableStateOf<OfficialBackup.BackupFile?>(null) }
        var deleteBackup by remember { mutableStateOf<OfficialBackup.BackupFile?>(null) }
        var confirmUpdate by remember { mutableStateOf(false) }
        var confirmRollback by remember { mutableStateOf(false) }
        var confirmRuntime by remember { mutableStateOf<String?>(null) }
        var confirmPortableExport by remember { mutableStateOf(false) }
        var portableExportMask by rememberSaveable { mutableIntStateOf(1) }
        var clearAllLogs by remember { mutableStateOf(false) }
        var confirmPortableImport by remember { mutableStateOf(false) }
        var confirmDiagnostics by remember { mutableStateOf(false) }
        var viewOnlineUpdate by remember { mutableStateOf(false) }
        var requestedComponentCheck by remember { mutableLongStateOf(-1) }
        var showLanguage by remember { mutableStateOf(false) }
        var storagePrompt by remember { mutableStateOf<Pair<RuntimeStorageAdvice, () -> Unit>?>(null) }
        var confirmLan by remember { mutableStateOf<Pair<ServiceId, Boolean>?>(null) }
        var lanAddresses by remember { mutableStateOf(emptyList<String>()) }
        var resources by remember { mutableStateOf(ResourceSnapshot()) }
        val resourceMonitor = remember { ResourceMonitor(this@MainActivity) }
        val platformStatuses = rememberMessagePlatforms(state)
        // 消息通道配置弹窗：首页点击通道卡片后在此浮起，不跳全屏页。
        var configPlatform by remember { mutableStateOf<MessagePlatform?>(null) }
        // 记忆弹窗：首页「记忆」入口点击后在此浮起。
        var memoryDialog by remember { mutableStateOf(false) }
        var personaDialog by remember { mutableStateOf(false) }
        var modelDialog by remember { mutableStateOf(false) }
        var skillsDialog by remember { mutableStateOf(false) }
        fun openHermes(route: String = "") {
            startActivity(Intent(this@MainActivity, WebUiActivity::class.java).putExtra("serviceId", ServiceId.HERMES.name)
                .apply { if (route in HermesWebRoutes.allowed) putExtra(HermesWebRoutes.EXTRA, route) })
        }
        val exportPortable = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
            if (uri != null) RuntimeService.command(this@MainActivity, "export-backup", sourceUri = uri.toString(), backupSelectionMask = portableExportMask)
        }
        val exportDiagnostics = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
            if (uri != null) RuntimeService.command(this@MainActivity, "export-diagnostics", sourceUri = uri.toString())
        }
        LaunchedEffect(state.sharedExport) {
            state.sharedExport?.let { path ->
                RuntimeStore.state.update { if (it.sharedExport == path) it.copy(sharedExport = null) else it }
                runCatching { SharedExports.launch(this@MainActivity, File(path), "application/zip") }.onFailure {
                    Toast.makeText(this@MainActivity, AppText.get(R.string.export_failed), Toast.LENGTH_LONG).show()
                }
            }
        }
        val importPortable = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                RuntimeService.command(this@MainActivity, "prepare-backup", sourceUri = uri.toString())
            }
        }
        val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
        val terminal = remember { TerminalPage(this@MainActivity) { permission.launch(Manifest.permission.POST_NOTIFICATIONS) } }
        DisposableEffect(terminal) { onDispose { terminal.close() } }
        val exportLog = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
            val category = exportCategory
            exportCategory = null
            if (uri != null && category != null) lifecycleScope.launch {
                val result = withContext(Dispatchers.IO) { runCatching {
                    contentResolver.openOutputStream(uri, "w")!!.bufferedWriter(Charsets.UTF_8).use {
                        RuntimeStore.log(this@MainActivity, category).exportTo(it)
                    }
                } }
                Toast.makeText(this@MainActivity, if (result.isSuccess) AppText.get(R.string.ui_redacted_logs_exported) else AppText.get(R.string.ui_log_export_failed_please_retry), Toast.LENGTH_LONG).show()
            } else if (uri != null) Toast.makeText(this@MainActivity, AppText.get(R.string.ui_export_interrupted_export_the_logs_again), Toast.LENGTH_LONG).show()
        }
        fun command(operation: String, id: ServiceId? = null, backupId: String? = null, updateId: String? = null) {
            val send: () -> Unit = {
                if (Build.VERSION.SDK_INT >= 33 && operation != "stop") permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                RuntimeService.command(this@MainActivity, operation, id, backupId, updateId = updateId)
            }
            if (operation in setOf("initialize", "start", "restart", "apply-runtime", "repair-runtime")) {
                if (RuntimeStore.state.value.busy || storagePrompt != null) return
                val preparation = RuntimeStore.beginRequest()
                lifecycleScope.launch {
                    try {
                        val advice = withContext(Dispatchers.IO) { RuntimeStorageAdvice.beforeOperation(this@MainActivity, operation) }
                        if (advice?.shouldWarn == true) storagePrompt = advice to send else send()
                    } catch (failure: CancellationException) { throw failure }
                    catch (failure: Exception) {
                        val problem = OperationProblem.failed(operation, state.phase,
                            failure.userFacingMessage() ?: AppText.get(R.string.problem_unknown_failure))
                        RuntimeStore.state.update { it.copy(error = problem.summary, problem = problem) }
                    } finally { RuntimeStore.endRequest(preparation) }
                }
            } else send()
        }
        fun startGateway() {
            lifecycleScope.launch {
                try {
                    withContext(Dispatchers.IO) { HermesGateway.start(this@MainActivity) }
                } catch (e: Exception) {
                    showNotice("Hermes", e.message ?: AppText.get(R.string.ui_start_failed))
                }
            }
        }
        fun stopGateway() {
            lifecycleScope.launch {
                withContext(Dispatchers.IO) { HermesGateway.stop(this@MainActivity) }
            }
        }
        fun restartGateway() {
            lifecycleScope.launch {
                try {
                    withContext(Dispatchers.IO) { HermesGateway.restart(this@MainActivity) }
                } catch (e: Exception) {
                    showNotice("Hermes", e.message ?: AppText.get(R.string.ui_restart_failed))
                }
            }
        }
        fun launchWebView() {
            // 不做端口前置探测：Webapp 由 gateway 提供，端口在网关启动后稍晚才就绪，
            // 预先探测会把"还在起"误判成"没启动"。真连不上时由 WebView 自身兜底。
            startActivity(Intent(this@MainActivity, HermesWebActivity::class.java)
                .putExtra("url", HermesGateway.DASHBOARD_URL))
        }
        fun openDashboard() {
            // 网页端页面由 apps/desktop/dist-webapp 这份 Vite 产物提供，而它不随 rootfs
            // 镜像带下来（官方安装脚本负责构建，本 App 只解压镜像），`hermes update` 后
            // 旧产物还会被标记过期。bundle 不在时网关不提供页面，所以先做一次只读检查：
            // 正常就直接打开，缺失或过期才征得同意后构建。
            when (HermesGateway.webappBundleState(this)) {
                HermesGateway.WebappBundle.Ready -> launchWebView()
                HermesGateway.WebappBundle.Missing -> {
                    webappBuildPrompt = AppText.get(R.string.ui_webapp_bundle_missing_title) to
                        AppText.get(R.string.ui_webapp_bundle_missing_body)
                }
                HermesGateway.WebappBundle.Stale -> {
                    webappBuildPrompt = AppText.get(R.string.ui_webapp_bundle_stale_title) to
                        AppText.get(R.string.ui_webapp_bundle_stale_body)
                }
            }
        }
        fun buildWebappBundle() {
            webappBuildPrompt = null
            lifecycleScope.launch {
                webappBuilding = true
                val ok = try {
                    withContext(Dispatchers.IO) { HermesGateway.buildWebappBundle(this@MainActivity) }
                } catch (e: Exception) {
                    showNotice("Hermes", e.message ?: AppText.get(R.string.ui_webapp_bundle_build_failed))
                    false
                }
                webappBuilding = false
                // 构建成功才进页面；失败时留在首页，让用户从日志看原因。
                if (ok) launchWebView() else showNotice("Hermes", AppText.get(R.string.ui_webapp_bundle_build_failed))
            }
        }
        fun openLogs(category: LogCategory) {
            logService = category
            logText = ""
            logPaused = false
            logViewerVisible = true
        }
        fun back() {
            when {
                selectedService != null -> {
                    if (intent.hasExtra("openService")) finish()
                    else { selectedService = null; serviceRoute = ServiceRoute.STATUS; logViewerVisible = false; logText = "" }
                }
                logViewerVisible -> { logViewerVisible = false; logText = "" }
                page == ManagerPage.SETTINGS && settingsRoute != SettingsRoute.ROOT -> settingsRoute = settingsRoute.parent
                else -> page = ManagerPage.HOME
            }
        }
        fun settingsAction(action: SettingAction) {
            when (action) {
                SettingAction.VERSIONS -> showVersions = true
                SettingAction.CHECK_UPDATE -> { requestedComponentCheck = state.componentCheckSerial; viewOnlineUpdate = true; command("check-update") }
                SettingAction.CHECK_APP_UPDATE -> startActivity(Intent(this@MainActivity, ManagerUpdateActivity::class.java))
                SettingAction.STORAGE_USAGE -> startActivity(Intent(this@MainActivity, StorageUsageActivity::class.java))
                SettingAction.LANGUAGE -> showLanguage = true
                SettingAction.ONLINE_UPDATE -> {
                    requestedComponentCheck = if (state.latestUpdate == null) state.componentCheckSerial else -1
                    if (state.latestUpdate == null) command("check-update")
                    viewOnlineUpdate = true
                }
                SettingAction.APPLY_UPDATE -> { HermesUpdater.reset(); confirmUpdate = true }
                SettingAction.ROLLBACK -> { confirmRollback = true }
                SettingAction.APPLY_RUNTIME -> confirmRuntime = "apply-runtime"
                SettingAction.ROLLBACK_RUNTIME -> confirmRuntime = "rollback-runtime"
                SettingAction.CREATE_BACKUP -> lifecycleScope.launch {
                    backupBusy = true; backupMessage = null
                    val (ok, out) = withContext(Dispatchers.IO) { OfficialBackup.create(this@MainActivity) }
                    if (ok) officialBackups = withContext(Dispatchers.IO) { OfficialBackup.list(this@MainActivity) }
                    backupMessage = if (ok) AppText.get(R.string.backup_export_complete) else out
                    backupBusy = false
                }
                SettingAction.BACKUPS -> lifecycleScope.launch {
                    backupBusy = true
                    officialBackups = withContext(Dispatchers.IO) { OfficialBackup.list(this@MainActivity) }
                    showBackups = true
                    backupBusy = false
                }
                SettingAction.DATA_RETENTION -> showDataRetention = true
                SettingAction.EXPORT_PORTABLE -> confirmPortableExport = true
                SettingAction.IMPORT_PORTABLE -> importPortable.launch(arrayOf("application/zip", "application/octet-stream", "application/x-zip-compressed"))
                SettingAction.LOGS -> openLogs(LogCategory.MANAGER)
                SettingAction.RUNTIME_LOGS -> openLogs(LogCategory.RUNTIME)
                SettingAction.CLEAR_LOGS -> clearAllLogs = true
                SettingAction.DIAGNOSTICS -> confirmDiagnostics = true
                SettingAction.ENVIRONMENT_CHECK -> { showEnvironmentCheck = true; command("check-environment") }
                SettingAction.EXTENSIONS -> startActivity(Intent(this@MainActivity, ExtensionsActivity::class.java))
                SettingAction.PERMISSIONS -> startActivity(Intent(this@MainActivity, DebugAccessActivity::class.java))
                SettingAction.APP_SETTINGS -> startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                SettingAction.BATTERY -> backgroundGuide = BackgroundTopic.BATTERY
                SettingAction.NOTIFICATIONS -> backgroundGuide = BackgroundTopic.NOTIFICATIONS
                SettingAction.UNRESTRICTED -> backgroundGuide = BackgroundTopic.UNRESTRICTED
                SettingAction.AUTOSTART -> backgroundGuide = BackgroundTopic.AUTOSTART
                SettingAction.TASK_LOCK -> backgroundGuide = BackgroundTopic.TASKS
                SettingAction.BACKGROUND_HELP -> backgroundGuide = BackgroundTopic.HELP
                SettingAction.LICENSES -> startActivity(Intent(this@MainActivity, ThirdPartyNoticesActivity::class.java))
            }
        }
        val canGoBack = logViewerVisible || selectedService != null || page != ManagerPage.HOME
        val showBackButton = logViewerVisible || selectedService != null || page == ManagerPage.SETTINGS && settingsRoute != SettingsRoute.ROOT
        BackHandler(enabled = canGoBack) { back() }
        val lifecycleOwner = LocalLifecycleOwner.current
        LaunchedEffect(page, selectedService, logViewerVisible, lifecycleOwner) {
            if (page == ManagerPage.HOME && selectedService == null && !logViewerVisible) lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (isActive) {
                    resources = resourceMonitor.sample()
                    RuntimeStore.state.update { it.copy(storageSpace = StorageSpaceReading(resources.storageAvailableBytes, resources.checkedAtMillis)) }
                    delay(15_000)
                }
            }
        }
        LaunchedEffect(logViewerVisible, logService, logPaused, lifecycleOwner) {
            if (logViewerVisible) lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                if (logPaused && logText.isEmpty()) {
                    // Rotation restores the pause preference, not the potentially large log text.
                    logText = withContext(Dispatchers.IO) { RuntimeStore.log(this@MainActivity, logService).tail() }
                }
                while (isActive && !logPaused) {
                    logText = withContext(Dispatchers.IO) { RuntimeStore.log(this@MainActivity, logService).tail() }
                    delay(2000)
                }
            }
        }
        LaunchedEffect(Unit) {
            while (isActive) {
                lanAddresses = withContext(Dispatchers.IO) { LanAccess.addresses(this@MainActivity) }
                // 网关状态探测：让面板跟随真实进程（含网页面板的启停操作）；
                // 同时每次 tick 检查 busy 是否超时卡死，超时则强制复位。
                HermesGateway.releaseStuckBusy()
                withContext(Dispatchers.IO) { HermesGateway.probeState(this@MainActivity) }
                delay(5000)
            }
        }
        Scaffold(
            containerColor = UiTokens.containerColor(),
            contentWindowInsets = if (page == ManagerPage.TERMINAL || page == ManagerPage.WEBSITES || page == ManagerPage.TASKS) WindowInsets(0, 0, 0, 0) else ScaffoldDefaults.contentWindowInsets,
            topBar = { if (!showTaxonomy && page != ManagerPage.TERMINAL && page != ManagerPage.WEBSITES && page != ManagerPage.TASKS) ManagerHeader(page, state,
                title = if (logViewerVisible) AppText.get(R.string.ui_logs, logService.label) else selectedService?.let { "${it.label} · ${serviceRoute.title}" }
                    ?: settingsRoute.takeIf { page == ManagerPage.SETTINGS && it != SettingsRoute.ROOT }?.title,
                onBack = if (showBackButton) ({ back() }) else null,
                onOpenSettings = { page = ManagerPage.SETTINGS; settingsRoute = SettingsRoute.ROOT },
                actions = {
                    if (page == ManagerPage.MEMORY) {
                        TextButton(onClick = { showTaxonomy = true }) {
                            Text(AppText.get(R.string.mnemo_taxonomy_open))
                        }
                    }
                }) },
            bottomBar = { if (!showTaxonomy) { if (selectedService != null) ServiceBottomBar(if (logViewerVisible) ServiceRoute.LOGS else serviceRoute) { route ->
                if (route == ServiceRoute.LOGS) openLogs(LogCategory.valueOf(requireNotNull(selectedService).name))
                else { logViewerVisible = false; logText = ""; serviceRoute = route }
            } else if (page != ManagerPage.SETTINGS && (page != ManagerPage.TERMINAL || !WindowInsets.isImeVisible)) ManagerBottomBar(page) {
                page = it; logViewerVisible = false; logText = ""; selectedService = null; settingsRoute = SettingsRoute.ROOT
            } } },
        ) { insets ->
            if (logViewerVisible) ManagerLogViewer(logText, logPaused,
                onPause = { logPaused = !logPaused }, onCopy = { copy(AppText.get(R.string.ui_current_logs), logText) }, onExport = {
                    exportCategory = logService
                    exportLog.launch("hermes-${logService.name.lowercase()}-${System.currentTimeMillis()}.log")
                }, onClear = { RuntimeService.command(this@MainActivity, "clear-logs", logCategory = logService.name); logText = "" }, shareCategory = logService,
                modifier = Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets)
                    .padding(horizontal = 16.dp).padding(bottom = 12.dp))
            else when (page) {
                ManagerPage.HOME -> Box(Modifier.fillMaxSize().background(UiTokens.backgroundBrush())) {
                    HomeWaveBackdrop()
                    Box(Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets)
                        .padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
                    val id = selectedService
                    if (id == null) HermesHome(state, network, resources, platformStatuses,
                        onCommand = { operation -> command(operation, ServiceId.HERMES) },
                        onDetails = { selectedService = ServiceId.HERMES; serviceRoute = ServiceRoute.STATUS },
                        onOpen = { openHermes(it) }, onLogs = { openLogs(LogCategory.HERMES) },
                        onPlatforms = { platform -> configPlatform = platform },
                        onNotice = { title, text -> showNotice(title, text) },
                        onSetupHermes = { page = ManagerPage.TERMINAL },
                        onOpenDashboard = { openDashboard() },
                        onOpenMemory = { memoryDialog = true },
                        onOpenPersona = { personaDialog = true },
                        onOpenModel = { modelDialog = true },
                        onOpenSkills = { skillsDialog = true },
                        gatewayState = gatewayState,
                        onStartGateway = { startGateway() },
                        onStopGateway = { stopGateway() },
                        onRestartGateway = { restartGateway() })
                    else FixedServiceDetails(id, serviceRoute, state, lanAddresses,
                        onNavigate = { serviceRoute = it }, onCommand = { command(it, id) },
                        onOpen = { startActivity(Intent(this@MainActivity, WebUiActivity::class.java).putExtra("serviceId", id.name)) },
                        onLogs = { openLogs(LogCategory.valueOf(id.name)) }, onLan = { confirmLan = id to it },
                        onExternal = { external(it) }, onCopy = { label, value -> copy(label, value) },
                        onNotice = { title, text -> showNotice(title, text) }, credentialContent = { CredentialControls(id) })
                    // 通道配置弹窗：Dialog 浮在整页之上，首页自动压暗；保存后状态刷新。
                    configPlatform?.let { platform ->
                        ChannelConfigDialog(
                            schema = ChannelConfigRegistry.schema(platform),
                            onDismiss = { configPlatform = null },
                            onSaved = { configPlatform = null },
                        )
                    }
                    if (memoryDialog) MemoryDialog(onDismiss = { memoryDialog = false })
                    if (personaDialog) MemoryDialog(personaMode = true, onDismiss = { personaDialog = false })
                    if (modelDialog) ModelConfigDialog(onDismiss = { modelDialog = false })
                    if (skillsDialog) SkillsDialog(onDismiss = { skillsDialog = false })
                    }
                }
                ManagerPage.TERMINAL -> terminal.Screen(Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets))
                ManagerPage.TASKS -> HermesCronScreen(Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets)
                    .padding(horizontal = 16.dp).padding(bottom = 12.dp))
                ManagerPage.WEBSITES -> GuestFileManagerScreen(
                    modifier = Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets)
                        .padding(horizontal = 16.dp).padding(bottom = 12.dp))
                ManagerPage.MEMORY -> MnemoScreen(
                    modifier = Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets)
                        .padding(horizontal = 16.dp).padding(bottom = 12.dp),
                    showTaxonomy = showTaxonomy, onTaxonomyChange = { showTaxonomy = it })
                ManagerPage.SETTINGS -> Box(Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets)
                    .padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
                    FixedManagerSettings(settingsRoute, state, onNavigate = { settingsRoute = it },
                        onAction = { settingsAction(it) }, onNotice = { title, text -> showNotice(title, text) },
                        backupCount = officialBackups.size,
                        )
                }
            }
        }
        if (showLanguage) LanguageDialog(onDismiss = { showLanguage = false }) { language ->
            showLanguage = false
            AppLanguage.set(this@MainActivity, language)
            if (Build.VERSION.SDK_INT < 33) recreate()
        }
        storagePrompt?.let { (advice, send) ->
            RuntimeStorageDialog(advice, onContinue = { storagePrompt = null; send() },
                onDismiss = { storagePrompt = null })
        }
        if (showVersions) ProjectAboutDialog(state, onDismiss = { showVersions = false }, onAuthor = {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(ProjectIdentity.AUTHOR_URL))) }
                .onFailure { Toast.makeText(this@MainActivity, AppText.get(R.string.ui_no_browser_found_visit, ProjectIdentity.AUTHOR_URL), Toast.LENGTH_LONG).show() }
        })
        backgroundGuide?.let { BackgroundGuideDialog(it) { backgroundGuide = null } }
        if (showEnvironmentCheck) EnvironmentCheckDialog(state,
            onCheck = { command("check-environment") }, onRepair = { showEnvironmentCheck = false; confirmRuntime = "repair-environment" },
            onMaintenance = { showEnvironmentCheck = false; settingsRoute = SettingsRoute.ENVIRONMENT },
            onDismiss = { showEnvironmentCheck = false },
            onShare = { showEnvironmentCheck = false; command("share-diagnostics") })
        shownProblem?.let { problem -> OperationProblemDialog(problem, state.busy,
            onCheck = { shownProblem = null; showEnvironmentCheck = true; command("check-environment") },
            onShare = { shownProblem = null; command("share-diagnostics") },
            onLogs = { shownProblem = null; openLogs(LogCategory.MANAGER) }, onDismiss = { shownProblem = null }) }
        message?.let { (title, text) -> AlertDialog(onDismissRequest = { message = null }, title = { Text(title) },
            text = { Text(text, Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton(onClick = { message = null }) { Text(AppText.get(R.string.ui_close)) } },
            dismissButton = { TextButton(onClick = { message = null; openLogs(LogCategory.MANAGER) }) { Text(AppText.get(R.string.ui_view_manager_logs)) } }) }
        // 网页端前端 bundle 缺失/过期：构建要几分钟，先问过用户再动手。
        webappBuildPrompt?.let { (title, text) ->
            AlertDialog(onDismissRequest = { webappBuildPrompt = null }, title = { Text(title) },
                text = { Text(text) },
                confirmButton = { TextButton(onClick = { buildWebappBundle() }) { Text(AppText.get(R.string.ui_webapp_bundle_build_now)) } },
                dismissButton = { TextButton(onClick = { webappBuildPrompt = null }) { Text(AppText.get(R.string.ui_close)) } })
        }
        if (webappBuilding) AlertDialog(onDismissRequest = {}, title = { Text(AppText.get(R.string.ui_webapp_bundle_building)) },
            text = { LinearProgressIndicator(Modifier.fillMaxWidth()) }, confirmButton = {})
        confirmRuntime?.let { operation ->
            val targeted = operation == "repair-environment"
            val reverting = operation == "rollback-runtime"
            val repairing = operation == "repair-runtime"
            AlertDialog(onDismissRequest = { confirmRuntime = null }, title = { Text(if (targeted) AppText.get(R.string.repair_auto_title) else if (repairing) AppText.get(R.string.ui_redeploy_runtime_resources) else if (reverting) AppText.get(R.string.ui_rollback_entire_runtime_confirm) else AppText.get(R.string.ui_upgrade_the_bundled_runtime)) },
                text = { Text(if (targeted) AppText.get(R.string.repair_confirmation) else if (repairing) AppText.get(R.string.ui_prepare_the_runtime_bundled_with_this_apk_stop_both)
                    else if (reverting) AppText.get(R.string.ui_back_up_current_data_then_restore_the_previous_runtime)
                    else AppText.get(R.string.ui_verify_and_prepare_the_full_bundled_runtime_stop_both),
                    Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) },
                confirmButton = { TextButton(enabled = !state.busy, onClick = { confirmRuntime = null; command(operation) }) { Text(if (targeted) AppText.get(R.string.repair_start) else if (repairing) AppText.get(R.string.ui_back_up_and_repair) else if (reverting) AppText.get(R.string.ui_back_up_and_roll_back) else AppText.get(R.string.ui_back_up_and_upgrade)) } },
                dismissButton = { TextButton(onClick = { confirmRuntime = null }) { Text(AppText.get(R.string.common_cancel)) } })
        }
        confirmLan?.let { (id, enabled) ->
            AlertDialog(onDismissRequest = { confirmLan = null }, title = { Text(AppText.get(R.string.ui_lan_access_for, if (enabled) AppText.get(R.string.ui_enable) else AppText.get(R.string.ui_close), id.label)) },
                text = { Text(if (enabled) AppText.get(R.string.ui_allow_other_devices_to_access_this_dashboard_through_the)
                    else AppText.get(R.string.ui_restrict_this_dashboard_to_the_phone_the_service_will)) },
                confirmButton = { TextButton(onClick = { confirmLan = null; command(if (enabled) "enable-lan" else "disable-lan", id) }) { Text(if (enabled) AppText.get(R.string.ui_enable_and_apply) else AppText.get(R.string.ui_disable_and_apply)) } },
                dismissButton = { TextButton(onClick = { confirmLan = null }) { Text(AppText.get(R.string.common_cancel)) } })
        }
        if (confirmDiagnostics) AlertDialog(onDismissRequest = { confirmDiagnostics = false }, title = { Text(AppText.get(R.string.ui_export_diagnostics_confirm)) },
            text = { Text(AppText.get(R.string.ui_includes_the_device_model_versions_runtime_status_and_redacted)) },
            confirmButton = { TextButton(enabled = !state.busy, onClick = { confirmDiagnostics = false; command("share-diagnostics") }) { Text(AppText.get(R.string.export_share)) } },
            dismissButton = { TextButton(enabled = !state.busy, onClick = { confirmDiagnostics = false; exportDiagnostics.launch("hermes-diagnostics-${System.currentTimeMillis()}.zip") }) { Text(AppText.get(R.string.export_save)) } })
        if (showDataRetention) DataRetentionDialog(
            onPortableBackup = { showDataRetention = false; settingsRoute = SettingsRoute.BACKUPS },
            onDismiss = { showDataRetention = false })
        if (confirmPortableExport) PortableBackupExportDialog(onExport = { selection ->
            portableExportMask = selection.mask
            confirmPortableExport = false
            exportPortable.launch("hermes-portable-${System.currentTimeMillis()}.zip")
        }, onShare = { selection ->
            confirmPortableExport = false
            RuntimeService.command(this@MainActivity, "share-backup", backupSelectionMask = selection.mask)
        }, onDismiss = { confirmPortableExport = false })
        if (clearAllLogs) AlertDialog(onDismissRequest = { clearAllLogs = false }, title = { Text(AppText.get(R.string.logs_clear_all)) },
            text = { Text(AppText.get(R.string.logs_clear_all_confirm)) },
            confirmButton = { TextButton(onClick = { clearAllLogs = false; command("clear-all-logs") }) { Text(AppText.get(R.string.logs_clear)) } },
            dismissButton = { TextButton(onClick = { clearAllLogs = false }) { Text(AppText.get(R.string.common_cancel)) } })
        if (confirmPortableImport) state.portableImport?.let { backup ->
            val date = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.DEFAULT, java.text.DateFormat.DEFAULT, AppText.locale).format(java.util.Date(backup.createdAt))
            AlertDialog(onDismissRequest = { confirmPortableImport = false }, title = { Text(AppText.get(R.string.ui_restore_this_portable_backup)) },
                text = { Text(AppText.get(R.string.backup_restore_summary, date, portableScopeLabel(backup.scopes), AppText.get(R.string.backup_cross_version_hint)),
                    Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) },
                confirmButton = { TextButton(onClick = { confirmPortableImport = false; command("apply-backup") }) { Text(AppText.get(R.string.ui_back_up_and_import)) } },
                dismissButton = { TextButton(onClick = { confirmPortableImport = false }) { Text(AppText.get(R.string.common_cancel)) } })
        }
        backupMessage?.let { msg -> AlertDialog(onDismissRequest = { backupMessage = null }, title = { Text(AppText.get(R.string.ui_local_backups)) },
            text = { Text(msg) }, confirmButton = { TextButton(onClick = { backupMessage = null }) { Text(AppText.get(R.string.ui_ok)) } }) }
        if (showBackups) AlertDialog(onDismissRequest = { showBackups = false }, title = { Text(AppText.get(R.string.ui_local_backups)) }, text = {
            Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(AppText.get(R.string.backup_contents_hint), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (backupBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (officialBackups.isEmpty() && !backupBusy) Text(AppText.get(R.string.ui_no_backups_yet))
                officialBackups.forEach { backup ->
                    val date = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.DEFAULT, java.text.DateFormat.DEFAULT, AppText.locale).format(java.util.Date(backup.createdAt))
                    Text(date, style = MaterialTheme.typography.titleSmall)
                    Text(AppText.get(R.string.ui_mb_entries, AppText.get(R.string.backup_scope_hermes), backup.sizeBytes / 1024 / 1024, 1), style = MaterialTheme.typography.bodySmall)
                    Row {
                        TextButton(onClick = { restoreBackup = backup }, enabled = !backupBusy) { Text(AppText.get(R.string.ui_restore)) }
                        TextButton(onClick = { deleteBackup = backup }, enabled = !backupBusy) { Text(AppText.get(R.string.ui_delete)) }
                    }
                    HorizontalDivider()
                }
            }
        }, confirmButton = { TextButton(onClick = { showBackups = false }) { Text(AppText.get(R.string.ui_close)) } })
        restoreBackup?.let { backup ->
            AlertDialog(onDismissRequest = { restoreBackup = null }, title = { Text(AppText.get(R.string.ui_restore_this_backup)) },
                text = { Text(AppText.get(R.string.backup_cross_version_hint)) },
                confirmButton = { TextButton(onClick = {
                    val path = backup.path; restoreBackup = null; showBackups = false
                    lifecycleScope.launch {
                        backupBusy = true
                        val (ok, out) = withContext(Dispatchers.IO) { OfficialBackup.restore(this@MainActivity, path) }
                        backupBusy = false
                        backupMessage = if (ok) AppText.get(R.string.backup_import_complete) else out.takeLast(300)
                    }
                }) { Text(AppText.get(R.string.ui_back_up_and_import)) } },
                dismissButton = { TextButton(onClick = { restoreBackup = null }) { Text(AppText.get(R.string.common_cancel)) } })
        }
        deleteBackup?.let { backup ->
            AlertDialog(onDismissRequest = { deleteBackup = null }, title = { Text(AppText.get(R.string.ui_delete_this_local_backup)) },
                text = { Text(AppText.get(R.string.ui_only_the_selected_backup_file_is_deleted_data_currently)) },
                confirmButton = { TextButton(onClick = {
                    val name = backup.name; deleteBackup = null
                    lifecycleScope.launch {
                        backupBusy = true
                        OfficialBackup.delete(this@MainActivity, name)
                        officialBackups = withContext(Dispatchers.IO) { OfficialBackup.list(this@MainActivity) }
                        backupBusy = false
                    }
                }) { Text(AppText.get(R.string.ui_delete)) } },
                dismissButton = { TextButton(onClick = { deleteBackup = null }) { Text(AppText.get(R.string.common_cancel)) } })
        }
        val updateLabel = "Hermes"
        val onlineVersion = state.latestUpdate
        if (confirmUpdate) {
            val check = remember(confirmUpdate, hermesUpdate.success) { HermesUpdater.loadCheckResult(this@MainActivity) }
            AlertDialog(
                onDismissRequest = { if (!hermesUpdate.busy) confirmUpdate = false },
                title = { Text(AppText.get(R.string.ui_view_prepared_update)) },
                text = {
                    Column(Modifier.fillMaxWidth().heightIn(max = 400.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        when {
                            hermesUpdate.error != null -> Text(hermesUpdate.error!!, color = MaterialTheme.colorScheme.error)
                            hermesUpdate.success -> Text(AppText.get(R.string.ui_hermes_update_done))
                            hermesUpdate.busy -> {
                                Text(hermesUpdate.detail.ifBlank { AppText.get(R.string.ui_hermes_update_now) })
                                LinearProgressIndicator(Modifier.fillMaxWidth())
                                if (hermesUpdate.log.isNotBlank()) Text(hermesUpdate.log.takeLast(600), style = MaterialTheme.typography.bodySmall)
                            }
                            check.at == 0L -> Text(AppText.get(R.string.ui_hermes_update_not_checked))
                            check.available && check.version != null -> {
                                Text(AppText.get(R.string.ui_hermes_update_available, check.version), style = MaterialTheme.typography.titleMedium)
                                Text(AppText.get(R.string.ui_hermes_update_flow), style = MaterialTheme.typography.bodySmall)
                            }
                            check.version != null -> Text(AppText.get(R.string.ui_hermes_update_up_to_date, check.version))
                            else -> Text(check.message ?: AppText.get(R.string.ui_hermes_update_not_checked))
                        }
                    }
                },
                confirmButton = {
                    if (!hermesUpdate.busy && !hermesUpdate.success && check.available && check.version != null) {
                        TextButton(onClick = {
                            lifecycleScope.launch {
                                HermesUpdater.reset()
                                runCatching { HermesUpdater.updateHermes(this@MainActivity) }
                                    .onSuccess { command("check-update") }
                            }
                        }) { Text(AppText.get(R.string.ui_hermes_update_now)) }
                    }
                },
                dismissButton = { TextButton(enabled = !hermesUpdate.busy, onClick = { confirmUpdate = false }) { Text(AppText.get(R.string.ui_close)) } }
            )
        }
        LaunchedEffect(viewOnlineUpdate, state.busy, state.error) {
            if (viewOnlineUpdate && !state.busy && state.error != null) viewOnlineUpdate = false
        }
        val checkedComponent = requestedComponentCheck < state.componentCheckSerial
        if (viewOnlineUpdate && onlineVersion == null && checkedComponent && !state.busy && state.error == null) {
            AlertDialog(onDismissRequest = { viewOnlineUpdate = false }, title = { Text(AppText.get(R.string.ui_check_for_updates)) },
                text = { Text(state.notice.orEmpty()) }, confirmButton = { TextButton(onClick = { viewOnlineUpdate = false }) { Text(AppText.get(R.string.ui_close)) } })
        }
        if (viewOnlineUpdate && onlineVersion != null && checkedComponent && !state.busy && state.error == null) {
            val update = onlineVersion
            val canUpgrade = update.version != state.versions[updateLabel]
            AlertDialog(onDismissRequest = { viewOnlineUpdate = false }, title = { Text("$updateLabel ${update.version}") },
                text = { Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("${update.channel} · ${if (update.bytes > 0) Formatter.formatFileSize(this@MainActivity, update.bytes) else AppText.get(R.string.upstream_size_unknown)}")
                    ReleaseNotes(update.notes, baseUrl = "https://github.com/NousResearch/hermes-agent/")
                    Text(if (canUpgrade) AppText.get(R.string.upstream_flow_hint) else
                        AppText.get(R.string.upstream_latest, updateLabel, update.version), style = MaterialTheme.typography.bodySmall)
                } },
                confirmButton = { if (canUpgrade) TextButton(onClick = { viewOnlineUpdate = false; command("update-online", updateId = update.id) }) { Text(AppText.get(R.string.upstream_download_install)) } },
                dismissButton = { TextButton(onClick = { viewOnlineUpdate = false }) { Text(AppText.get(R.string.ui_close)) } })
        }
        if (confirmRollback) AlertDialog(onDismissRequest = { confirmRollback = false }, title = { Text(AppText.get(R.string.ui_roll_back_and_its_data, updateLabel)) },
            text = { Text(AppText.get(R.string.ui_back_up_current_data_then_restore_the_program_and)) },
            confirmButton = { TextButton(onClick = { confirmRollback = false; command("rollback") }) { Text(AppText.get(R.string.ui_back_up_and_roll_back_65fe8)) } },
            dismissButton = { TextButton(onClick = { confirmRollback = false }) { Text(AppText.get(R.string.common_cancel)) } })
    }

    @Composable private fun CredentialControls(id: ServiceId) {
        val manager by RuntimeStore.state.collectAsStateWithLifecycle()
        val label = AppText.get(R.string.ui_hermes_initial_password)
        val owner = LocalLifecycleOwner.current
        var revealed by remember(id) { mutableStateOf<String?>(null) }
        var loading by remember(id) { mutableStateOf(false) }
        var request by remember(id) { mutableIntStateOf(0) }
        var confirmReset by remember(id) { mutableStateOf(false) }
        LaunchedEffect(manager.busy) { if (manager.busy) { request++; revealed = null; loading = false } }
        DisposableEffect(owner, id) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_STOP) { request++; revealed = null; loading = false }
            }
            owner.lifecycle.addObserver(observer)
            onDispose { request++; revealed = null; loading = false; owner.lifecycle.removeObserver(observer) }
        }
        fun readCredential(onRead: (String) -> Unit) {
            val attempt = ++request
            loading = true
            lifecycleScope.launch {
                val value = withContext(Dispatchers.IO) { WebUiCredentials.read(this@MainActivity, id) }
                if (attempt == request && owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                    loading = false
                    if (value == null) Toast.makeText(this@MainActivity, AppText.get(R.string.ui_credentials_are_generated_at_first_startup_use_your_existing), Toast.LENGTH_SHORT).show()
                    else onRead(value)
                }
            }
        }
        Text(label, style = MaterialTheme.typography.bodySmall)
        Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer, MaterialTheme.shapes.small).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(revealed ?: "••••••••", modifier = Modifier.weight(1f), fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.bodyMedium)
            IconButton(onClick = {
                if (revealed != null) { request++; revealed = null }
                else readCredential { revealed = it }
            }, enabled = !loading && !manager.busy) {
                Icon(painterResource(if (revealed == null) R.drawable.ic_visibility else R.drawable.ic_visibility_off),
                    contentDescription = "${if (revealed == null) AppText.get(R.string.ui_show) else AppText.get(R.string.ui_hide)} $label")
            }
        }
        ManagerActionButton(AppText.get(R.string.ui_copy_with_value, label), { readCredential { copy(label, it, sensitive = true) } }, tone = ActionTone.NEUTRAL, enabled = !loading && !manager.busy)
        ManagerActionButton(AppText.get(R.string.credentials_reset_password), {
            request++; revealed = null; confirmReset = true
        }, tone = ActionTone.NEUTRAL, enabled = manager.componentsReady && !manager.busy && !loading)
        if (confirmReset) AlertDialog(onDismissRequest = { confirmReset = false },
            title = { Text(AppText.get(R.string.credentials_reset_password)) },
            text = { Text(AppText.get(R.string.credentials_reset_hermes_notice)) },
            confirmButton = { TextButton(onClick = {
                confirmReset = false; request++; revealed = null
                RuntimeService.command(this@MainActivity, "reset-webui-password", id)
            }) { Text(AppText.get(R.string.credentials_reset_confirm)) } },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text(AppText.get(R.string.common_cancel)) } })
    }

    private fun copy(label: String, value: String, sensitive: Boolean = false) {
        val clip = ClipData.newPlainText(label, value)
        if (sensitive) clip.description.extras = android.os.PersistableBundle().apply {
            putBoolean("android.content.extra.IS_SENSITIVE", true)
        }
        getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        Toast.makeText(this, AppText.get(R.string.ui_copied, label), Toast.LENGTH_SHORT).show()
    }
    private fun external(url: String, localBackend: Boolean = true) {
        if (localBackend) Toast.makeText(this, AppText.get(R.string.ui_you_may_need_to_sign_in_separately_in_the), Toast.LENGTH_SHORT).show()
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            .onFailure { Toast.makeText(this, AppText.get(R.string.ui_no_browser_available), Toast.LENGTH_SHORT).show() }
    }
}
