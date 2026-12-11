package dev.vwtotp.wear

import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.DimensionBuilders.sp
import androidx.wear.protolayout.DimensionBuilders.wrap
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import dev.vwtotp.core.TotpAccount

class TotpTileService : TileService() {

    override fun onTileRequest(requestParams: RequestBuilders.TileRequest): ListenableFuture<TileBuilders.Tile> {
        val store = SecureVaultStore(applicationContext)
        val cache = store.loadCache()
        val topAccounts = cache.sortedAccounts().take(4)

        val rootLayout = buildTileLayout(topAccounts)
        val timeline = TimelineBuilders.Timeline.Builder()
            .addTimelineEntry(
                TimelineBuilders.TimelineEntry.Builder()
                    .setLayout(
                        LayoutElementBuilders.Layout.Builder()
                            .setRoot(rootLayout)
                            .build(),
                    )
                    .build(),
            )
            .build()

        val tile = TileBuilders.Tile.Builder()
            .setResourcesVersion(RESOURCES_VERSION)
            .setTileTimeline(timeline)
            .build()

        return Futures.immediateFuture(tile)
    }

    override fun onTileResourcesRequest(
        requestParams: RequestBuilders.ResourcesRequest,
    ): ListenableFuture<ResourceBuilders.Resources> {
        return Futures.immediateFuture(
            ResourceBuilders.Resources.Builder()
                .setVersion(RESOURCES_VERSION)
                .build(),
        )
    }

    private fun buildTileLayout(accounts: List<TotpAccount>): LayoutElementBuilders.LayoutElement {
        val contentColumn = LayoutElementBuilders.Column.Builder()
            .setWidth(expand())
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)

        contentColumn.addContent(
            LayoutElementBuilders.Text.Builder()
                .setText("BitwardenWatch")
                .setFontStyle(
                    LayoutElementBuilders.FontStyle.Builder()
                        .setSize(sp(13f))
                        .setWeight(LayoutElementBuilders.FONT_WEIGHT_BOLD)
                        .setColor(argb(0xFF93C5FD.toInt()))
                        .build(),
                )
                .build(),
        )

        contentColumn.addContent(spacerHeight(8f))

        if (accounts.isEmpty()) {
            contentColumn.addContent(
                buildActionPill(
                    label = "打开 BitwardenWatch",
                    accountId = null,
                    bgColor = 0xFF1E3A8A.toInt(),
                ),
            )
        } else {
            val rows = accounts.chunked(2)
            rows.forEachIndexed { rowIdx, rowItems ->
                val row = LayoutElementBuilders.Row.Builder()
                    .setWidth(wrap())
                    .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                rowItems.forEachIndexed { colIdx, account ->
                    row.addContent(buildAccountTileChip(account))
                    if (colIdx < rowItems.lastIndex) {
                        row.addContent(spacerWidth(8f))
                    }
                }
                contentColumn.addContent(row.build())
                if (rowIdx < rows.lastIndex) {
                    contentColumn.addContent(spacerHeight(8f))
                }
            }
            contentColumn.addContent(spacerHeight(8f))
            contentColumn.addContent(
                buildActionPill(
                    label = "全部",
                    accountId = null,
                    bgColor = 0xFF27272A.toInt(),
                ),
            )
        }

        return LayoutElementBuilders.Box.Builder()
            .setWidth(expand())
            .setHeight(expand())
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .setModifiers(
                ModifiersBuilders.Modifiers.Builder()
                    .setBackground(
                        ModifiersBuilders.Background.Builder()
                            .setColor(argb(0xFF000000.toInt()))
                            .build(),
                    )
                    .setPadding(
                        ModifiersBuilders.Padding.Builder()
                            .setAll(dp(12f))
                            .build(),
                    )
                    .build(),
            )
            .addContent(contentColumn.build())
            .build()
    }

    private fun buildAccountTileChip(account: TotpAccount): LayoutElementBuilders.LayoutElement {
        val badgeColor = avatarColorFor(account.name)
        val initial = account.name.trim().take(1).uppercase().ifEmpty { "?" }
        val shortName = account.name.trim().take(7)

        val inner = LayoutElementBuilders.Column.Builder()
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .addContent(
                LayoutElementBuilders.Box.Builder()
                    .setWidth(dp(26f))
                    .setHeight(dp(26f))
                    .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                    .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                    .setModifiers(
                        ModifiersBuilders.Modifiers.Builder()
                            .setBackground(
                                ModifiersBuilders.Background.Builder()
                                    .setColor(argb(badgeColor))
                                    .setCorner(
                                        ModifiersBuilders.Corner.Builder()
                                            .setRadius(dp(13f))
                                            .build(),
                                    )
                                    .build(),
                            )
                            .build(),
                    )
                    .addContent(
                        LayoutElementBuilders.Text.Builder()
                            .setText(initial)
                            .setFontStyle(
                                LayoutElementBuilders.FontStyle.Builder()
                                    .setSize(sp(13f))
                                    .setWeight(LayoutElementBuilders.FONT_WEIGHT_BOLD)
                                    .setColor(argb(0xFFFFFFFF.toInt()))
                                    .build(),
                            )
                            .build(),
                    )
                    .build(),
            )
            .addContent(spacerHeight(3f))
            .addContent(
                LayoutElementBuilders.Text.Builder()
                    .setText(shortName)
                    .setMaxLines(1)
                    .setFontStyle(
                        LayoutElementBuilders.FontStyle.Builder()
                            .setSize(sp(11f))
                            .setColor(argb(0xFFF4F4F5.toInt()))
                            .build(),
                    )
                    .build(),
            )
            .build()

        return LayoutElementBuilders.Box.Builder()
            .setWidth(dp(68f))
            .setHeight(dp(56f))
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .setModifiers(
                ModifiersBuilders.Modifiers.Builder()
                    .setBackground(
                        ModifiersBuilders.Background.Builder()
                            .setColor(argb(0xFF18181B.toInt()))
                            .setCorner(
                                ModifiersBuilders.Corner.Builder()
                                    .setRadius(dp(16f))
                                    .build(),
                            )
                            .build(),
                    )
                    .setClickable(buildLaunchClickable("acct_${account.id}", account.id))
                    .build(),
            )
            .addContent(inner)
            .build()
    }

    private fun buildActionPill(
        label: String,
        accountId: String?,
        bgColor: Int,
    ): LayoutElementBuilders.LayoutElement {
        return LayoutElementBuilders.Box.Builder()
            .setWidth(wrap())
            .setHeight(dp(28f))
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .setModifiers(
                ModifiersBuilders.Modifiers.Builder()
                    .setBackground(
                        ModifiersBuilders.Background.Builder()
                            .setColor(argb(bgColor))
                            .setCorner(
                                ModifiersBuilders.Corner.Builder()
                                    .setRadius(dp(14f))
                                    .build(),
                            )
                            .build(),
                    )
                    .setPadding(
                        ModifiersBuilders.Padding.Builder()
                            .setStart(dp(14f))
                            .setEnd(dp(14f))
                            .build(),
                    )
                    .setClickable(buildLaunchClickable("open_all", accountId))
                    .build(),
            )
            .addContent(
                LayoutElementBuilders.Text.Builder()
                    .setText(label)
                    .setFontStyle(
                        LayoutElementBuilders.FontStyle.Builder()
                            .setSize(sp(11f))
                            .setColor(argb(0xFFFFFFFF.toInt()))
                            .build(),
                    )
                    .build(),
            )
            .build()
    }

    private fun buildLaunchClickable(id: String, accountId: String?): ModifiersBuilders.Clickable {
        val activityBuilder = ActionBuilders.AndroidActivity.Builder()
            .setPackageName(packageName)
            .setClassName(MainActivity::class.java.name)
        if (accountId != null) {
            activityBuilder.addKeyToExtraMapping(
                MainActivity.EXTRA_ACCOUNT_ID,
                ActionBuilders.AndroidStringExtra.Builder().setValue(accountId).build(),
            )
        }
        val launchAction = ActionBuilders.LaunchAction.Builder()
            .setAndroidActivity(activityBuilder.build())
            .build()
        return ModifiersBuilders.Clickable.Builder()
            .setId(id)
            .setOnClick(launchAction)
            .build()
    }

    private fun spacerHeight(heightDp: Float) =
        LayoutElementBuilders.Spacer.Builder().setHeight(dp(heightDp)).build()

    private fun spacerWidth(widthDp: Float) =
        LayoutElementBuilders.Spacer.Builder().setWidth(dp(widthDp)).build()

    companion object {
        private const val RESOURCES_VERSION = "1"
    }
}

internal fun avatarColorFor(name: String): Int {
    val palette = intArrayOf(
        0xFF2563EB.toInt(),
        0xFF0891B2.toInt(),
        0xFF059669.toInt(),
        0xFF7C3AED.toInt(),
        0xFFD97706.toInt(),
        0xFFDB2777.toInt(),
        0xFF4F46E5.toInt(),
    )
    val idx = (name.hashCode() and 0x7FFFFFFF) % palette.size
    return palette[idx]
}
