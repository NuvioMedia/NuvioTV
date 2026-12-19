package com.nuvio.tv.ev.apps

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import com.nuvio.tv.ev.EvColors
import com.nuvio.tv.ev.EvFocusCard
import com.nuvio.tv.ev.EvText
import com.nuvio.tv.ev.live.LiveTvActivity

data class LaunchableApp(
    val label: String,
    val packageName: String,
    val banner: ImageBitmap?,
    val launch: (Context) -> Unit
)

object AppShortcuts {
    /** Shown first, in this order, when installed. */
    val favorites = listOf(
        "com.turkcell.ott",                 // TV+
        "com.mediatek.wwtv.tvcenter",       // Canlı TV (anten/uydu)
        "com.google.android.youtube.tv",
        "com.spotify.tv.android",
        "com.kick.mobile",
        "com.xiaomi.smarthome.tv.global4",
        "com.android.vending",
        "com.android.tv.settings"
    )

    private val friendlyNames = mapOf(
        "com.turkcell.ott" to "TV+",
        "com.mediatek.wwtv.tvcenter" to "Canlı TV (Anten)",
        "com.android.tv.settings" to "Ayarlar"
    )

    fun load(context: Context): List<LaunchableApp> {
        val pm = context.packageManager
        val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
        val resolved = pm.queryIntentActivities(query, 0)
            .filter { it.activityInfo.packageName != context.packageName }
            .distinctBy { it.activityInfo.packageName }

        val apps = resolved.map { info ->
            val pkg = info.activityInfo.packageName
            val drawable = runCatching { info.activityInfo.loadBanner(pm) ?: info.activityInfo.applicationInfo.loadBanner(pm) }.getOrNull()
                ?: runCatching { info.loadIcon(pm) }.getOrNull()
            val bitmap = runCatching { drawable?.toBitmap(320, 180)?.asImageBitmap() }.getOrNull()
            LaunchableApp(
                label = friendlyNames[pkg] ?: info.loadLabel(pm).toString(),
                packageName = pkg,
                banner = bitmap,
                launch = { ctx -> launchPackage(ctx, pkg) }
            )
        }
        val iptv = LaunchableApp(
            label = "IPTV (Xtream)",
            packageName = context.packageName + ".live",
            banner = null,
            launch = { ctx -> ctx.startActivity(Intent(ctx, LiveTvActivity::class.java)) }
        )
        val favIndex = favorites.withIndex().associate { it.value to it.index }
        val sorted = apps.sortedWith(
            compareBy<LaunchableApp> { favIndex[it.packageName] ?: Int.MAX_VALUE }.thenBy { it.label.lowercase() }
        )
        // IPTV right after TV+ / Canlı TV.
        val insertAt = sorted.indexOfFirst { (favIndex[it.packageName] ?: Int.MAX_VALUE) > 1 }.let { if (it < 0) sorted.size else it }
        return sorted.toMutableList().apply { add(insertAt, iptv) }
    }

    fun launchPackage(context: Context, pkg: String) {
        val pm: PackageManager = context.packageManager
        val intent = pm.getLeanbackLaunchIntentForPackage(pkg) ?: pm.getLaunchIntentForPackage(pkg) ?: return
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
    }
}

class AppsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val apps = AppShortcuts.load(this)
        setContent { AppsScreen(apps) { it.launch(this) } }
    }
}

@Composable
private fun AppsScreen(apps: List<LaunchableApp>, onLaunch: (LaunchableApp) -> Unit) {
    val first = remember { FocusRequester() }
    Column(
        Modifier
            .fillMaxSize()
            .background(EvColors.Background)
            .padding(horizontal = 48.dp, vertical = 32.dp)
    ) {
        EvText("Uygulamalar", size = 34, bold = true)
        Spacer(Modifier.height(20.dp))
        LazyVerticalGrid(
            columns = GridCells.Fixed(5),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            items(apps, key = { it.packageName }) { app ->
                val isFirst = app === apps.firstOrNull()
                EvFocusCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(if (isFirst) Modifier.focusRequester(first) else Modifier),
                    onClick = { onLaunch(app) }
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .aspectRatio(16f / 9f)
                                .background(EvColors.Background),
                            contentAlignment = Alignment.Center
                        ) {
                            if (app.banner != null) {
                                Image(
                                    bitmap = app.banner,
                                    contentDescription = app.label,
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                EvText(app.label, size = 22, bold = true)
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        EvText(app.label, size = 16)
                    }
                }
            }
        }
    }
    LaunchedEffect(Unit) { kotlinx.coroutines.delay(150); runCatching { first.requestFocus() } }
}
