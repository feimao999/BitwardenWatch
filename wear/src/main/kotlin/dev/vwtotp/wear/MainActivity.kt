package dev.vwtotp.wear

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.CompactButton
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.OutlinedButton
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import coil.compose.AsyncImage
import coil.request.CachePolicy
import coil.request.ImageRequest
import dev.vwtotp.core.TotpAccount
import dev.vwtotp.core.TotpGenerator
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val DEFAULT_VISIBLE_LIMIT = 10

class MainActivity : ComponentActivity() {
    private val viewModel: WearViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIntent(intent)
        setContent {
            MaterialTheme {
                WearTotpRoot(viewModel = viewModel)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        val accountId = intent?.getStringExtra(EXTRA_ACCOUNT_ID)
        if (!accountId.isNullOrBlank()) {
            viewModel.openAccount(accountId)
        }
    }

    companion object {
        const val EXTRA_ACCOUNT_ID = "extra_account_id"
    }
}

@Composable
private fun WearTotpRoot(viewModel: WearViewModel) {
    val state by viewModel.uiState.collectAsState()
    var showUnpairConfirm by remember { mutableStateOf(false) }

    AppScaffold {
        when {
            state.isInitializing -> Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(modifier = Modifier.size(28.dp))
            }

            !state.isPaired -> UnpairedScreen()

            showUnpairConfirm -> UnpairConfirmScreen(
                onCancel = { showUnpairConfirm = false },
                onConfirm = {
                    showUnpairConfirm = false
                    viewModel.unpair()
                },
            )

            state.selectedAccountId != null -> {
                val account = state.accounts.firstOrNull { it.id == state.selectedAccountId }
                if (account != null) {
                    BackHandler { viewModel.openAccount(null) }
                    TotpDetailScreen(
                        account = account,
                        isPinned = account.id in state.pinnedIds,
                        onTogglePin = { viewModel.togglePin(account.id) },
                        onBack = { viewModel.openAccount(null) },
                    )
                } else {
                    LaunchedEffect(Unit) { viewModel.openAccount(null) }
                }
            }

            else -> AccountListScreen(
                state = state,
                onSelectAccount = { viewModel.openAccount(it.id) },
                onSyncNow = viewModel::syncNow,
                onToggleShowAll = viewModel::toggleShowAll,
                onRequestUnpair = { showUnpairConfirm = true },
            )
        }
    }
}

@Composable
private fun UnpairedScreen() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .padding(horizontal = 18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_shield),
                contentDescription = null,
                tint = Color(0xFF60A5FA),
                modifier = Modifier.size(32.dp),
            )
            Text(
                text = "等待手机配对",
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                textAlign = TextAlign.Center,
            )
            Text(
                text = "请在手机打开「BitwardenWatch 配对」完成登录，配对后会自动同步。",
                fontSize = 12.sp,
                color = Color(0xFFA1A1AA),
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun AccountListScreen(
    state: WearUiState,
    onSelectAccount: (TotpAccount) -> Unit,
    onSyncNow: () -> Unit,
    onToggleShowAll: () -> Unit,
    onRequestUnpair: () -> Unit,
) {
    val listState = rememberScalingLazyListState(initialCenterItemIndex = 1)
    val visibleAccounts = remember(state.accounts, state.showAll) {
        if (state.showAll || state.accounts.size <= DEFAULT_VISIBLE_LIMIT) {
            state.accounts
        } else {
            state.accounts.take(DEFAULT_VISIBLE_LIMIT)
        }
    }
    val hasOverflow = state.accounts.size > DEFAULT_VISIBLE_LIMIT

    ScreenScaffold(scrollState = listState) {
        ScalingLazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
            contentPadding = PaddingValues(top = 24.dp, bottom = 36.dp, start = 10.dp, end = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            // Top refresh action right at the top of the list (scroll up to top -> tap to sync)
            item(key = "top_refresh") {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "BitwardenWatch",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF93C5FD),
                    )
                    CompactButton(
                        onClick = onSyncNow,
                        enabled = !state.isSyncing,
                        colors = ButtonDefaults.filledTonalButtonColors(),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            modifier = Modifier.padding(horizontal = 6.dp),
                        ) {
                            if (state.isSyncing) {
                                CircularProgressIndicator(modifier = Modifier.size(13.dp))
                                Text("同步中...", fontSize = 11.sp)
                            } else {
                                Icon(
                                    painter = painterResource(R.drawable.ic_refresh),
                                    contentDescription = "刷新同步",
                                    modifier = Modifier.size(14.dp),
                                )
                                Text(
                                    text = if (state.lastSyncEpochMs > 0L) {
                                        "刷新 · ${formatSyncTime(state.lastSyncEpochMs)}"
                                    } else {
                                        "刷新同步"
                                    },
                                    fontSize = 11.sp,
                                )
                            }
                        }
                    }
                }
            }

            if (!state.statusError.isNullOrBlank()) {
                item(key = "error") {
                    Text(
                        text = state.statusError,
                        fontSize = 11.sp,
                        color = Color(0xFFFCA5A5),
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }

            if (visibleAccounts.isEmpty()) {
                item(key = "empty") {
                    Text(
                        text = if (state.isSyncing) "正在同步..." else "暂无 TOTP 条目，请点击顶部刷新",
                        fontSize = 12.sp,
                        color = Color(0xFFA1A1AA),
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 12.dp),
                    )
                }
            } else {
                items(visibleAccounts, key = { it.id }) { account ->
                    AccountListRow(
                        account = account,
                        isPinned = account.id in state.pinnedIds,
                        onClick = { onSelectAccount(account) },
                    )
                }
            }

            if (hasOverflow) {
                item(key = "toggle_all") {
                    Button(
                        onClick = onToggleShowAll,
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.filledTonalButtonColors(),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(
                                painter = painterResource(
                                    if (state.showAll) R.drawable.ic_expand_less else R.drawable.ic_expand_more,
                                ),
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = if (state.showAll) {
                                    "收起（仅显示前 $DEFAULT_VISIBLE_LIMIT 个）"
                                } else {
                                    "显示全部（共 ${state.accounts.size} 个）"
                                },
                                fontSize = 12.sp,
                            )
                        }
                    }
                }
            }

            item(key = "unpair_btn") {
                OutlinedButton(
                    onClick = onRequestUnpair,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_delete),
                            contentDescription = null,
                            modifier = Modifier.size(15.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("解绑账号", fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun AccountListRow(
    account: TotpAccount,
    isPinned: Boolean,
    onClick: () -> Unit,
) {
    FilledTonalButton(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            SiteAvatar(
                name = account.name,
                iconUrl = account.iconUrl,
                size = 30.dp,
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = account.name,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (account.username.isNotBlank()) {
                    Text(
                        text = account.username,
                        fontSize = 11.sp,
                        color = Color(0xFFA1A1AA),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (isPinned) {
                Spacer(Modifier.width(4.dp))
                Icon(
                    painter = painterResource(R.drawable.ic_pin_filled),
                    contentDescription = "已置顶",
                    tint = Color(0xFF60A5FA),
                    modifier = Modifier.size(14.dp),
                )
            } else if (account.favorite) {
                Spacer(Modifier.width(4.dp))
                Icon(
                    painter = painterResource(R.drawable.ic_star),
                    contentDescription = "收藏",
                    tint = Color(0xFFFBBF24),
                    modifier = Modifier.size(14.dp),
                )
            }
        }
    }
}

@Composable
private fun TotpDetailScreen(
    account: TotpAccount,
    isPinned: Boolean,
    onTogglePin: () -> Unit,
    onBack: () -> Unit,
) {
    val spec = remember(account.totpRaw) {
        runCatching { TotpGenerator.parse(account.totpRaw) }.getOrNull()
    }
    var nowSec by remember { mutableLongStateOf(System.currentTimeMillis() / 1000L) }

    LaunchedEffect(Unit) {
        while (true) {
            nowSec = System.currentTimeMillis() / 1000L
            delay(500L)
        }
    }

    val totpCode = remember(spec, nowSec) {
        spec?.let { TotpGenerator.generate(it, nowSec) }
    }
    val remaining = totpCode?.remainingSeconds ?: 0
    val period = totpCode?.periodSeconds ?: 30
    val targetProgress = (remaining.toFloat() / period.toFloat()).coerceIn(0f, 1f)
    val animatedProgress by animateFloatAsState(
        targetValue = targetProgress,
        animationSpec = tween(durationMillis = 450),
        label = "totp_arc",
    )
    val ringColor = when {
        remaining <= 5 -> Color(0xFFEF4444)
        remaining <= 10 -> Color(0xFFF59E0B)
        else -> Color(0xFF3B82F6)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .padding(5.dp),
        ) {
            val stroke = Stroke(width = 5.dp.toPx(), cap = StrokeCap.Round)
            drawArc(
                color = Color(0xFF27272A),
                startAngle = -90f,
                sweepAngle = 360f,
                useCenter = false,
                style = stroke,
            )
            drawArc(
                color = ringColor,
                startAngle = -90f,
                sweepAngle = 360f * animatedProgress,
                useCenter = false,
                style = stroke,
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp, vertical = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                SiteAvatar(name = account.name, iconUrl = account.iconUrl, size = 22.dp)
                Spacer(Modifier.width(6.dp))
                Text(
                    text = account.name,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (account.username.isNotBlank()) {
                Text(
                    text = account.username,
                    fontSize = 11.sp,
                    color = Color(0xFFA1A1AA),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(Modifier.height(10.dp))

            Text(
                text = totpCode?.formatted() ?: "无效密钥",
                fontSize = 30.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                color = if (remaining <= 5) Color(0xFFFCA5A5) else Color.White,
                letterSpacing = 1.sp,
                maxLines = 1,
            )

            Spacer(Modifier.height(6.dp))

            Text(
                text = "${remaining}s",
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = ringColor,
            )

            Spacer(Modifier.height(8.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CompactButton(
                    onClick = onTogglePin,
                    colors = if (isPinned) {
                        ButtonDefaults.buttonColors(containerColor = Color(0xFF1D4ED8))
                    } else {
                        ButtonDefaults.filledTonalButtonColors()
                    },
                ) {
                    Icon(
                        painter = painterResource(
                            if (isPinned) R.drawable.ic_pin_filled else R.drawable.ic_pin_outlined,
                        ),
                        contentDescription = if (isPinned) "取消置顶" else "置顶",
                        modifier = Modifier.size(16.dp),
                    )
                }
                CompactButton(
                    onClick = onBack,
                    colors = ButtonDefaults.filledTonalButtonColors(),
                ) {
                    Text("返回", fontSize = 11.sp)
                }
            }
        }
    }
}

@Composable
private fun UnpairConfirmScreen(
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .padding(18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "确认解绑？",
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
            )
            Text(
                text = "将清除手表本地所有密钥与 TOTP 缓存",
                fontSize = 12.sp,
                color = Color(0xFFA1A1AA),
                textAlign = TextAlign.Center,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = onCancel) {
                    Text("取消", fontSize = 12.sp)
                }
                Button(
                    onClick = onConfirm,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFDC2626)),
                ) {
                    Text("清除", fontSize = 12.sp)
                }
            }
        }
    }
}

/**
 * Lightweight zero-subcomposition avatar for smooth 60fps Wear OS scrolling.
 * Renders colored monogram underneath and overlays a small 64px disk-cached favicon when loaded.
 */
@Composable
private fun SiteAvatar(
    name: String,
    iconUrl: String?,
    size: Dp,
) {
    val bgColor = remember(name) { Color(avatarColorFor(name)) }
    val initial = remember(name) { name.trim().take(1).uppercase().ifEmpty { "?" } }
    var imageLoaded by remember(iconUrl) { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(if (imageLoaded) Color.White else bgColor),
        contentAlignment = Alignment.Center,
    ) {
        if (!imageLoaded) {
            Text(
                text = initial,
                fontSize = (size.value * 0.48f).sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
            )
        }
        if (!iconUrl.isNullOrBlank()) {
            val context = LocalContext.current
            val request = remember(iconUrl) {
                ImageRequest.Builder(context)
                    .data(iconUrl)
                    .size(64, 64)
                    .diskCachePolicy(CachePolicy.ENABLED)
                    .memoryCachePolicy(CachePolicy.ENABLED)
                    .crossfade(false)
                    .build()
            }
            AsyncImage(
                model = request,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                onSuccess = { imageLoaded = true },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

private fun formatSyncTime(epochMs: Long): String {
    val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())
    return fmt.format(Date(epochMs))
}
