package app.flickwallet.model

import android.net.ConnectivityManager
import android.net.Network as AndroidNetwork
import android.net.NetworkCapabilities
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import app.flickwallet.FlickApp

internal class DeviceState(private val app: FlickApp) {
    internal val _online = MutableStateFlow(true)
    val online: StateFlow<Boolean> = _online

    fun watchConnectivity() {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        setOnline(cm.activeNetwork?.let(cm::getNetworkCapabilities)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true)
        cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: AndroidNetwork, caps: NetworkCapabilities) {
                setOnline(caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
            }

            override fun onLost(network: AndroidNetwork) = setOnline(false)
        })
    }

    @Volatile var onNetworkBack: () -> Unit = {}

    private fun setOnline(v: Boolean) {
        val back = v && !_online.value
        _online.value = v
        if (back) onNetworkBack()
    }

    internal val _foreground = MutableStateFlow(true)
}
