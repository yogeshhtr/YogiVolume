package com.yogi.volume

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.annotation.RequiresApi

/** Brings the floating button back after a restart or an app update. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        Store.init(ctx)
        if (!Store.bool("on", true)) return
        if (i.action == Intent.ACTION_MY_PACKAGE_REPLACED || Store.bool("boot", true)) VolumeService.start(ctx)
    }
}

/** Quick Settings tile: turn the floating button on or off. */
@RequiresApi(24)
class VolTile : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        val t = qsTile ?: return
        t.state = if (VolumeService.running) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        t.updateTile()
    }

    override fun onClick() {
        super.onClick()
        Store.init(this)
        if (VolumeService.running) VolumeService.stop(this)
        else if (VolumeService.canOverlay(this)) VolumeService.start(this)
        else {
            val i = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                if (Build.VERSION.SDK_INT >= 34)
                    startActivityAndCollapse(PendingIntent.getActivity(this, 9, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
                else startActivityAndCollapse(i)
            } catch (_: Exception) {}
        }
        qsTile?.let {
            it.state = if (Store.bool("on", true) && VolumeService.canOverlay(this)) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            it.updateTile()
        }
    }
}
