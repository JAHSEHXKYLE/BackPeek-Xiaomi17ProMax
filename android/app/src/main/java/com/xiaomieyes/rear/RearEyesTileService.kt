package com.xiaomieyes.rear

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast

/**
 * Quick Settings Tile in Xiaomi HyperOS Control Center.
 * One tap launches RearEyesActivity onto the rear display (via Shizuku or native multi-display).
 */
class RearEyesTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            state = Tile.STATE_INACTIVE
            label = getString(R.string.tile_label)
            updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        LanClient.ensureStarted(this)
        RearDisplayLauncher.launchOnRearScreen(this) { ok, msg ->
            if (!ok) {
                Toast.makeText(applicationContext, msg, Toast.LENGTH_LONG).show()
            }
        }
    }
}
