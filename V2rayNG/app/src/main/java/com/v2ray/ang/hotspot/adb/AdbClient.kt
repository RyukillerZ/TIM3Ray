package com.v2ray.ang.hotspot.adb

import android.os.Build
import android.util.Log
import com.v2ray.ang.hotspot.adb.AdbProtocol.ADB_AUTH_RSAPUBLICKEY
import com.v2ray.ang.hotspot.adb.AdbProtocol.ADB_AUTH_SIGNATURE
import com.v2ray.ang.hotspot.adb.AdbProtocol.ADB_AUTH_TOKEN
import com.v2ray.ang.hotspot.adb.AdbProtocol.A_AUTH
import com.v2ray.ang.hotspot.adb.AdbProtocol.A_CLSE
import com.v2ray.ang.hotspot.adb.AdbProtocol.A_CNXN
import com.v2ray.ang.hotspot.adb.AdbProtocol.A_MAXDATA
import com.v2ray.ang.hotspot.adb.AdbProtocol.A_OKAY
import com.v2ray.ang.hotspot.adb.AdbProtocol.A_OPEN
import com.v2ray.ang.hotspot.adb.AdbProtocol.A_STLS
import com.v2ray.ang.hotspot.adb.AdbProtocol.A_STLS_VERSION
import com.v2ray.ang.hotspot.adb.AdbProtocol.A_VERSION
import com.v2ray.ang.hotspot.adb.AdbProtocol.A_WRTE
import java.io.Closeable
import java.io.DataInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.net.ssl.SSLSocket

private const val TAG = "AdbClient"

class AdbClient(private val host: String, private val port: Int, private val key: AdbKey) : Closeable {

    private var socket = Socket()
    private lateinit var plainInputStream: DataInputStream
    private lateinit var plainOutputStream: DataOutputStream

    private var useTls = false
    private var nextId = 1

    private lateinit var tlsSocket: SSLSocket
    private lateinit var tlsInputStream: DataInputStream
    private lateinit var tlsOutputStream: DataOutputStream

    private val inputStream get() = if (useTls) tlsInputStream else plainInputStream
    private val outputStream get() = if (useTls) tlsOutputStream else plainOutputStream

    fun connect() {
        socket.connect(InetSocketAddress(host, port), CONNECT_MS)
        socket.tcpNoDelay = true
        // Long enough for the user to answer "Allow USB debugging?", should Android ask again.
        socket.soTimeout = ANSWER_MS
        plainInputStream = DataInputStream(socket.getInputStream())
        plainOutputStream = DataOutputStream(socket.getOutputStream())

        write(A_CNXN, A_VERSION, A_MAXDATA, "host::")

        var message = read()
        if (message.command == A_STLS) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
                error("Connect to adb with TLS is not supported before Android 9")
            }
            write(A_STLS, A_STLS_VERSION, 0)

            val sslContext = key.sslContext
            tlsSocket = sslContext.socketFactory.createSocket(socket, host, port, true) as SSLSocket
            tlsSocket.startHandshake()
            Log.d(TAG, "Handshake succeeded.")

            tlsInputStream = DataInputStream(tlsSocket.inputStream)
            tlsOutputStream = DataOutputStream(tlsSocket.outputStream)
            useTls = true

            message = read()
        } else if (message.command == A_AUTH) {
            if (message.command != A_AUTH && message.arg0 != ADB_AUTH_TOKEN) error("not A_AUTH ADB_AUTH_TOKEN")
            write(A_AUTH, ADB_AUTH_SIGNATURE, 0, key.sign(message.data))

            message = read()
            if (message.command != A_CNXN) {
                write(A_AUTH, ADB_AUTH_RSAPUBLICKEY, 0, key.adbPublicKey)
                message = read()
            }
        }

        if (message.command != A_CNXN) error("not A_CNXN")
        socket.soTimeout = 0
    }

    /** Runs [command] as the shell user and returns what it printed. Ends when the command does. */
    fun shell(command: String): String {
        socket.soTimeout = COMMAND_MS
        return open("shell:$command")
    }

    /** Has adbd restart with a TCP port. The connection does not survive that, so its end is no failure. */
    fun restartOnPort(port: Int) {
        socket.soTimeout = COMMAND_MS
        try {
            open("tcpip:$port")
        } catch (_: IOException) {
        }
    }

    private fun open(service: String): String {
        val localId = nextId++
        val output = ByteArrayOutputStream()
        write(A_OPEN, localId, 0, service)
        var isOpen = false
        while (true) {
            val message = read()
            // Left over from an earlier command on this connection.
            if (message.arg1 != localId) continue
            when (message.command) {
                A_OKAY -> isOpen = true
                A_WRTE -> {
                    message.data?.let { output.write(it) }
                    write(A_OKAY, localId, message.arg0)
                }

                A_CLSE -> {
                    if (!isOpen) throw IOException("adbd refused ${service.substringBefore(' ')}")
                    write(A_CLSE, localId, message.arg0)
                    return output.toString("UTF-8")
                }

                else -> throw IOException("unexpected answer from adbd")
            }
        }
    }

    private fun write(command: Int, arg0: Int, arg1: Int, data: ByteArray? = null) = write(AdbMessage(command, arg0, arg1, data))

    private fun write(command: Int, arg0: Int, arg1: Int, data: String) = write(AdbMessage(command, arg0, arg1, data))

    private fun write(message: AdbMessage) {
        outputStream.write(message.toByteArray())
        outputStream.flush()
        Log.d(TAG, "write ${message.toStringShort()}")
    }

    private fun read(): AdbMessage {
        val buffer = ByteBuffer.allocate(AdbMessage.HEADER_LENGTH).order(ByteOrder.LITTLE_ENDIAN)

        inputStream.readFully(buffer.array(), 0, 24)

        val command = buffer.int
        val arg0 = buffer.int
        val arg1 = buffer.int
        val dataLength = buffer.int
        val checksum = buffer.int
        val magic = buffer.int
        val data: ByteArray?
        if (dataLength >= 0) {
            data = ByteArray(dataLength)
            inputStream.readFully(data, 0, dataLength)
        } else {
            data = null
        }
        val message = AdbMessage(command, arg0, arg1, dataLength, checksum, magic, data)
        message.validateOrThrow()
        Log.d(TAG, "read ${message.toStringShort()}")
        return message
    }

    override fun close() {
        try {
            plainInputStream.close()
        } catch (e: Throwable) {
        }
        try {
            plainOutputStream.close()
        } catch (e: Throwable) {
        }
        try {
            socket.close()
        } catch (e: Exception) {
        }

        if (useTls) {
            try {
                tlsInputStream.close()
            } catch (e: Throwable) {
            }
            try {
                tlsOutputStream.close()
            } catch (e: Throwable) {
            }
            try {
                tlsSocket.close()
            } catch (e: Exception) {
            }
        }
    }

    private companion object {
        const val CONNECT_MS = 2_000
        const val ANSWER_MS = 30_000
        const val COMMAND_MS = 20_000
    }
}
