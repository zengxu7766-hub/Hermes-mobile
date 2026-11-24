package io.hermes.android

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.hermes.android.runtime.GuestFileManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 沙箱文件管理器：浏览 guest Ubuntu 内文件，点击文本文件查看/编辑。
 * 纯浏览界面，无重命名/删除；白色圆角卡片列表，简约移动端风格。
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable internal fun GuestFileManagerScreen(modifier: Modifier = Modifier) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var dir by remember { mutableStateOf("/root") }
    var entries by remember { mutableStateOf<List<GuestFileManager.Entry>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }

    LaunchedEffect(dir, attempt) {
        loading = true; error = null
        val r = withContext(Dispatchers.IO) { GuestFileManager.list(context, dir) }
        entries = GuestFileManager.parseListing(r.output, dir)
        error = if (r.ok) null else r.output.ifEmpty { AppText.get(R.string.filemgr_error) }
        loading = false
    }

    val bg = UiTokens.Semantic.BG_PAGE
    val titleColor = UiTokens.Semantic.TEXT_PRIMARY
    val muted = UiTokens.Semantic.TEXT_MUTED
    val primary = UiTokens.Semantic.PRIMARY
    val folderIconBg = UiTokens.Semantic.ICON_BG_ORANGE
    val scriptIconBg = UiTokens.Semantic.BLUE_PALE

    Column(modifier.fillMaxSize().background(bg)) {
        // ===== 大标题 + 刷新 =====
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(AppText.get(R.string.filemgr_title), Modifier.weight(1f),
                color = titleColor, fontSize = 30.sp, fontWeight = FontWeight.Bold)
            Box(
                Modifier.size(40.dp).clip(CircleShape).background(Color.White)
                    .clickable(enabled = !loading) { attempt++ },
                contentAlignment = Alignment.Center,
            ) {
                Icon(painterResource(R.drawable.ic_restart), AppText.get(R.string.filemgr_refresh),
                    Modifier.size(20.dp), tint = primary)
            }
        }

        // ===== 面包屑：返回上级 + 当前路径 =====
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                Modifier.size(34.dp).clip(CircleShape).background(Color.White)
                    .clickable { if (dir != "/") dir = dir.substringBeforeLast('/').ifEmpty { "/" } },
                contentAlignment = Alignment.Center,
            ) {
                Icon(painterResource(R.drawable.ic_back), AppText.get(R.string.filemgr_up),
                    Modifier.size(18.dp), tint = titleColor)
            }
            Text(if (dir == "/") AppText.get(R.string.filemgr_root) else "${AppText.get(R.string.filemgr_root)} / $dir",
                color = titleColor, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }

        Spacer(Modifier.height(12.dp))

        error?.let {
            Text(it, color = UiTokens.Semantic.ERROR, fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
        }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())

        // ===== 卡片列表 =====
        LazyColumn(
            Modifier.fillMaxWidth().weight(1f),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
        ) {
            items(entries, key = { it.path }) { e ->
                val isDir = e.isDir
                Row(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color.White)
                        .clickable {
                            if (isDir) dir = e.path
                            else FileEditorActivity.open(context, e.path, e.name)
                        }
                        .padding(horizontal = 14.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Box(
                        Modifier.size(40.dp).clip(RoundedCornerShape(12.dp))
                            .background(if (isDir) folderIconBg else scriptIconBg),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painterResource(if (isDir) R.drawable.ic_folder else R.drawable.ic_document),
                            null, Modifier.size(24.dp),
                            tint = if (isDir) Color.Unspecified else primary,
                        )
                    }
                    Column(Modifier.weight(1f)) {
                        Text(e.name, color = titleColor, fontSize = 15.sp,
                            fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            if (isDir) AppText.get(R.string.filemgr_folder) else "${e.size} B",
                            color = muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(18.dp), tint = muted)
                }
            }
        }
    }
}
