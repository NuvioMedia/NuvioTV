package com.nuvio.tv.ev

import android.content.Context
import android.content.Intent
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.LiveTv
import com.nuvio.tv.DrawerItem
import com.nuvio.tv.ev.apps.AppsActivity
import com.nuvio.tv.ev.live.LiveTvActivity

/**
 * The only touch points between upstream Nuvio and the "Ev" additions.
 * Upstream files call into this object from two small hooks in MainActivity, so a rebase
 * onto a new upstream version rarely conflicts.
 */
object EvHooks {
    const val ROUTE_LIVE = "ev_live_tv"
    const val ROUTE_APPS = "ev_apps"

    fun extraDrawerItems(): List<DrawerItem> = listOf(
        DrawerItem(route = ROUTE_LIVE, label = "Canlı TV", icon = Icons.Default.LiveTv),
        DrawerItem(route = ROUTE_APPS, label = "Uygulamalar", icon = Icons.Default.Apps)
    )

    /** Returns true when the route belongs to Ev and was handled here. */
    fun handleDrawerRoute(context: Context, route: String): Boolean {
        val target = when (route) {
            ROUTE_LIVE -> LiveTvActivity::class.java
            ROUTE_APPS -> AppsActivity::class.java
            else -> return false
        }
        runCatching {
            context.startActivity(
                Intent(context, target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK.takeIf { context !is android.app.Activity } ?: 0)
            )
        }
        return true
    }
}
