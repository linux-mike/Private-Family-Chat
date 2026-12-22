package app.familychat.android.media

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import app.familychat.core.media.NetworkKind

/** How the phone reaches the internet at this moment, as far as the rules for loading files care. */
fun networkKind(context: Context): NetworkKind {
    val cm = context.getSystemService(ConnectivityManager::class.java) ?: return NetworkKind.NONE
    val caps = try { cm.getNetworkCapabilities(cm.activeNetwork ?: return NetworkKind.NONE) } catch (e: SecurityException) { null } ?: return NetworkKind.NONE
    if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return NetworkKind.NONE
    val unmetered = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    return when {
        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> NetworkKind.WIFI
        // Wi-Fi that counts its data — another phone's hotspot, mostly — is paid for like mobile data.
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> if (unmetered) NetworkKind.WIFI else NetworkKind.MOBILE
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> if (roaming(context, caps)) NetworkKind.ROAMING else NetworkKind.MOBILE
        // Something else (a cable to a computer, Bluetooth): what counts is whether data on it costs money.
        unmetered -> NetworkKind.WIFI
        else -> NetworkKind.MOBILE
    }
}

private fun roaming(context: Context, caps: NetworkCapabilities): Boolean =
    if (Build.VERSION.SDK_INT >= 28) !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING)
    // Android 8 does not say it per connection; the phone as a whole knows.
    else try { context.getSystemService(android.telephony.TelephonyManager::class.java)?.isNetworkRoaming == true } catch (e: RuntimeException) { false }
