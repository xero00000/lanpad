package pad.lan.bridge

import android.app.Application

class LanPadApp : Application() {
    lateinit var bridge: BridgeRuntime
        private set

    override fun onCreate() {
        super.onCreate()
        bridge = BridgeRuntime(this)
    }
}
