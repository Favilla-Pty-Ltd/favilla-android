package io.favillakey.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/**
 * What the phone says about its own network, for a failure's explanation (firmware issue #166): a failed
 * connection to every server at once is as likely the phone as the servers. Read only when a connection
 * has failed; nothing is sent anywhere and nothing is logged.
 */
object NetState {
    const val OFFLINE = "This phone is offline."

    /** True when Android gives the app no network that claims the internet (the owner's correction on #166). */
    fun offline(ctx: Context): Boolean = try {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        caps == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    } catch (e: Exception) { false }

    /** One or two plain sentences, or "" when the phone reports nothing unusual. */
    fun note(ctx: Context): String = try {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val net = cm.activeNetwork
        val caps = net?.let { cm.getNetworkCapabilities(it) }
        val out = ArrayList<String>()
        if (net == null || caps == null) {
            out.add("Android gives Favilla no network at the moment: either the phone is offline, or Favilla's own access is turned off (Settings > Apps > Favilla > Mobile data and Wi-Fi) or held back by Data Saver.")
        } else {
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) out.add("The phone is connected but Android has not confirmed that this network reaches the internet.")
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) out.add("A VPN is on. If it filters apps or ports, it can stop these connections.")
            val lp = cm.getLinkProperties(net)
            if (lp != null && lp.isPrivateDnsActive && lp.privateDnsServerName != null) out.add("Private DNS is set to a provider of the owner's choosing. If it blocks a name, that server cannot be found.")
            if (cm.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED) out.add("Data Saver is on.")
        }
        out.joinToString(" ")
    } catch (e: Exception) { "" }
}
