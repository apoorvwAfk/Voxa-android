package app.voxa.dictation

import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.annotation.RequiresApi

@RequiresApi(Build.VERSION_CODES.N)
class VoxaTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        syncTileState()
    }

    override fun onClick() {
        super.onClick()
        VoxaEngine.init(this)
        VoxaEngine.toggleDictation(this)
        syncTileState()
    }

    private fun syncTileState() {
        val tile = qsTile ?: return
        when (VoxaEngine.phase) {
            "rec" -> {
                tile.state = Tile.STATE_ACTIVE
                tile.label = "Stop Voxa"
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = "Listening…"
                }
            }
            "busy" -> {
                tile.state = Tile.STATE_UNAVAILABLE
                tile.label = "Polishing…"
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = "Transcribing"
                }
            }
            else -> {
                tile.state = Tile.STATE_INACTIVE
                tile.label = "Voxa Dictate"
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = "Tap to speak"
                }
            }
        }
        tile.updateTile()
    }
}
