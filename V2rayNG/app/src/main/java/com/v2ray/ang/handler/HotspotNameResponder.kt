package com.v2ray.ang.handler

import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface

/**
 * TIM3Ray: answers for [NAME] on the phone's hotspot, so the other devices keep working when
 * Android gives the hotspot another address.
 *
 * Battery: it exists only while hotspot sharing is on and a hotspot is up ([HotspotAddressWatcher]
 * starts and stops it), listens on the hotspot interface only, and its one thread sleeps in
 * receive() until a device on the hotspot asks. No timer, no wake lock, no multicast lock.
 * No Android dependency, so it is tested on a plain JVM.
 */
object HotspotNameResponder {
    const val NAME = "tim3ray.local"

    private class Session(val interfaceName: String, val address: String, val socket: MulticastSocket)

    private var session: Session? = null

    /** Starts (or moves) the responder; returns false when the socket could not be set up. */
    @Synchronized
    fun start(interfaceName: String, address: String, log: (String, Exception) -> Unit): Boolean {
        session?.let { if (it.interfaceName == interfaceName && it.address == address && !it.socket.isClosed) return true }
        stop()
        var socket: MulticastSocket? = null
        return try {
            val nif = NetworkInterface.getByName(interfaceName) ?: return false
            val ip = InetAddress.getByName(address) as? Inet4Address ?: return false
            val group = InetSocketAddress(InetAddress.getByName(MdnsCodec.GROUP), MdnsCodec.PORT)
            // Unbound first: Android's own mDNS already holds the port, so reuse must be set before binding.
            val s = MulticastSocket(null)
            socket = s
            s.reuseAddress = true
            s.bind(InetSocketAddress(MdnsCodec.PORT))
            s.networkInterface = nif
            s.timeToLive = 255
            s.joinGroup(group, nif)
            val current = Session(interfaceName, address, s)
            session = current
            Thread({ serve(current, ip.address, group, log) }, "tim3-hotspot-name").apply { isDaemon = true }.start()
            true
        } catch (e: Exception) {
            socket?.close()
            log("could not answer for $NAME on $interfaceName", e)
            false
        }
    }

    @Synchronized
    fun stop() {
        // Closing wakes the thread out of receive() and leaves the group.
        session?.socket?.close()
        session = null
    }

    private fun serve(session: Session, ip: ByteArray, group: InetSocketAddress, log: (String, Exception) -> Unit) {
        val socket = session.socket
        try {
            // Tells devices that still remember the old address.
            val hello = MdnsCodec.response(NAME, ip, query = null, legacy = false)
            socket.send(DatagramPacket(hello, hello.size, group))
        } catch (e: Exception) {
            if (!socket.isClosed) log("could not announce $NAME", e)
        }
        val buffer = ByteArray(1500)
        var failures = 0
        while (!socket.isClosed) {
            try {
                val packet = DatagramPacket(buffer, buffer.size)
                socket.receive(packet)
                failures = 0
                val query = MdnsCodec.parseQuery(packet.data, packet.length, NAME) ?: continue
                if (!HotspotShareServer.isLanClient(packet.address)) continue
                val legacy = packet.port != MdnsCodec.PORT
                val answer = MdnsCodec.response(NAME, ip, query, legacy)
                val to = if (legacy || query.unicastWanted) InetSocketAddress(packet.address, packet.port) else group
                socket.send(DatagramPacket(answer, answer.size, to))
            } catch (e: Exception) {
                if (socket.isClosed) return
                // A broken interface would fail in a tight loop: give up after a few in a row.
                if (++failures >= MAX_FAILURES) {
                    log("stopped answering for $NAME", e)
                    socket.close()
                    return
                }
            }
        }
    }

    private const val MAX_FAILURES = 5
}
