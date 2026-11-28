package app.frame.launcher.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * §8.13 Network connectivity observer (`ConnectivityManager.NetworkCallback`).
 * Publishes internet availability as a reactive [StateFlow].
 */
class NetworkMonitor(context: Context) {
  private val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
  private val _isOnline = MutableStateFlow(checkCurrentOnline())
  val isOnline: StateFlow<Boolean> = _isOnline.asStateFlow()

  private var registered = false

  private val callback = object : ConnectivityManager.NetworkCallback() {
    override fun onAvailable(network: Network) {
      updateFromNetwork(network)
    }

    override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
      val validated = hasValidatedInternet(networkCapabilities)
      if (_isOnline.value != validated) {
        _isOnline.value = validated
      }
    }

    override fun onLost(network: Network) {
      _isOnline.value = checkCurrentOnline()
    }

    override fun onUnavailable() {
      _isOnline.value = false
    }
  }

  init {
    register()
  }

  private fun register() {
    val manager = cm ?: return
    if (registered) return
    runCatching {
      manager.registerDefaultNetworkCallback(callback)
      registered = true
    }
  }

  fun dispose() {
    val manager = cm ?: return
    if (!registered) return
    runCatching {
      manager.unregisterNetworkCallback(callback)
      registered = false
    }
  }

  private fun updateFromNetwork(network: Network) {
    val caps = cm?.getNetworkCapabilities(network)
    _isOnline.value = hasValidatedInternet(caps)
  }

  private fun checkCurrentOnline(): Boolean {
    val manager = cm ?: return false
    val active = manager.activeNetwork ?: return false
    return hasValidatedInternet(manager.getNetworkCapabilities(active))
  }

  private fun hasValidatedInternet(caps: NetworkCapabilities?): Boolean {
    if (caps == null) return false
    return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
      caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
  }
}
