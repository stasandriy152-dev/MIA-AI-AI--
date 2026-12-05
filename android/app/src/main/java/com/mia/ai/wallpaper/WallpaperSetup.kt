package com.mia.ai.wallpaper

import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.Toast
import com.mia.ai.R

object WallpaperSetup {
    /** Opens the system preview of Sofia's live wallpaper with its "Set wallpaper" button. */
    fun open(context: Context) {
        val direct = Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER)
            .putExtra(WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT, ComponentName(context, SofiaWallpaperService::class.java))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val chooser = Intent(WallpaperManager.ACTION_LIVE_WALLPAPER_CHOOSER).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val ok = runCatching { context.startActivity(direct) }.isSuccess || runCatching { context.startActivity(chooser) }.isSuccess
        if (!ok) Toast.makeText(context, R.string.wallpaper_unavailable, Toast.LENGTH_LONG).show()
    }
}
