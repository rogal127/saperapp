package com.saper.plugins.geolocation

import androidx.fragment.app.FragmentActivity
import com.nativephp.mobile.bridge.BridgeFunction
import com.nativephp.mobile.bridge.BridgeResponse

object SaperGeolocationFunctions {

    /**
     * Reports the Android location permission: "granted" (precise),
     * "approximate" (coarse only) or "denied".
     *
     * NativePHP builds this class once per MainActivity, when it registers
     * bridge functions, and hands it the activity. A plugin gets no other
     * hook into the activity, so its constructor is where the WebView
     * geolocation handler is installed.
     */
    class PermissionStatus(private val activity: FragmentActivity) : BridgeFunction {
        init {
            WebViewGeolocation.install(activity)
        }

        override fun execute(parameters: Map<String, Any>): Map<String, Any> {
            return BridgeResponse.success(mapOf("status" to LocationPermission.status(activity)))
        }
    }
}
