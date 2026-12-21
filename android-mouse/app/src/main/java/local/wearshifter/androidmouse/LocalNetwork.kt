package local.wearshifter.androidmouse

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.os.SystemClock
import local.wearshifter.core.LanClient
import local.wearshifter.core.LanComputer
import local.wearshifter.core.LanConnection
import local.wearshifter.core.LanProblem
import java.net.*
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.spec.ECGenParameterSpec

/** 仅使用手机当前 Wi-Fi。不会把局域网连接切到移动数据或 VPN。 */
internal class LocalNetwork(context: Context) {
    private val manager = context.applicationContext.getSystemService(ConnectivityManager::class.java)
    private data class Route(val network: Network, val local: Inet4Address, val prefix: Int) {
        fun accepts(ip: InetAddress) = ip.isSiteLocalAddress && LanClient.sameLan(local.address,prefix,ip.address)
    }
    @Suppress("DEPRECATION")
    private fun route(): Route {
        for (network in manager.allNetworks) {
            val caps = manager.getNetworkCapabilities(network) ?: continue
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) continue
            for (link in manager.getLinkProperties(network)?.linkAddresses.orEmpty()) {
                val ip = link.address as? Inet4Address ?: continue
                if (ip.isSiteLocalAddress && link.prefixLength in 1..30) return Route(network,ip,link.prefixLength)
            }
        }
        throw LanProblem("请连接与电脑同一局域网的 Wi-Fi")
    }

    private fun keys(): KeyPair {
        val alias = "WearShifter-LAN-v1"
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val entry = store.getEntry(alias,null) as? KeyStore.PrivateKeyEntry
        if (entry != null) return KeyPair(entry.certificate.publicKey,entry.privateKey)
        val spec = KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256).build()
        return KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC,"AndroidKeyStore").run {
            initialize(spec)
            generateKeyPair()
        }
    }

    fun discover(): List<LanComputer> {
        val route = route()
        val request = LanClient.request()
        val found = linkedMapOf<String,LanComputer>()
        DatagramSocket(null).use { socket ->
            route.network.bindSocket(socket)
            socket.broadcast = true
            socket.bind(InetSocketAddress(route.local,0))
            socket.soTimeout = 180
            val bytes = route.local.address
            for (bit in route.prefix until 32) {
                val mask = 1 shl (7-bit%8)
                bytes[bit/8] = (bytes[bit/8].toInt() or mask).toByte()
            }
            val target = InetAddress.getByAddress(bytes)
            val start = SystemClock.elapsedRealtime()
            var sent = 0
            val buffer = ByteArray(180)
            while (SystemClock.elapsedRealtime()-start < 1050 && found.size < 24) {
                if (SystemClock.elapsedRealtime()-start >= sent*380) {
                    socket.send(DatagramPacket(request,request.size,target,LanClient.PORT))
                    sent++
                }
                val packet = DatagramPacket(buffer,buffer.size)
                try { socket.receive(packet) } catch (_: SocketTimeoutException) { continue }
                if (packet.port!=LanClient.PORT || !route.accepts(packet.address)) continue
                val address = packet.address.hostAddress ?: continue
                val pc = LanClient.parseReply(request,buffer.copyOf(packet.length),address) ?: continue
                found[address] = pc
            }
        }
        return found.values.toList()
    }

    fun accept(listener: ServerSocket, ready: (String)->Unit): Socket {
        val current=route()
        return LanClient.acceptLocal(listener,current.local,current.prefix,ready)
    }

    fun open(raw: Socket, pc: LanComputer, pair: Boolean, approve: (String)->Boolean): LanConnection {
        val route = route()
        if (pc.fromPc) {
            if (!route.accepts(raw.inetAddress)) throw LanProblem("Wi-Fi 已变化，请重新连接")
            val target=pc.copy(address=requireNotNull(raw.inetAddress.hostAddress))
            return LanClient.authenticate(raw,target,keys(),pair,approve)
        }
        val bytes = LanClient.privateAddress(pc.address) ?: throw LanProblem("请输入电脑的局域网 IPv4 地址")
        val address = InetAddress.getByAddress(bytes)
        if (!route.accepts(address)) throw LanProblem("手机与电脑需在同一局域网，请核对 IP")
        route.network.bindSocket(raw)
        raw.connect(InetSocketAddress(address,LanClient.PORT),2400)
        return LanClient.authenticate(raw,pc,keys(),pair,approve)
    }
}
