package uk.co.bigirl.sender

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import io.github.jacobtabak.tsnet.Listener
import io.github.jacobtabak.tsnet.Node
import io.github.jacobtabak.tsnet.Tsnet
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

private const val PROXY_USER = "bigirl"
private const val NANO_PORT = 8082
private val NANO_ADDRESS = byteArrayOf(100, 68, 249.toByte(), 56)

internal fun requestNano(port: Int, password: String, method: String, path: String): Pair<Int, String> {
    require(method == "GET" || method == "POST")
    require(path in setOf("/status", "/session/start", "/session/stop"))
    Socket().use { socket ->
        socket.connect(InetSocketAddress("127.0.0.1", port), 3_000)
        socket.soTimeout = 2_500
        val input = DataInputStream(socket.getInputStream())
        val output = DataOutputStream(socket.getOutputStream())
        output.write(byteArrayOf(5, 1, 2))
        output.flush()
        check(input.readUnsignedByte() == 5 && input.readUnsignedByte() == 2)
        val user = PROXY_USER.toByteArray(StandardCharsets.US_ASCII)
        val secret = password.toByteArray(StandardCharsets.US_ASCII)
        output.writeByte(1)
        output.writeByte(user.size)
        output.write(user)
        output.writeByte(secret.size)
        output.write(secret)
        output.flush()
        check(input.readUnsignedByte() == 1 && input.readUnsignedByte() == 0)
        output.write(byteArrayOf(5, 1, 0, 1))
        output.write(NANO_ADDRESS)
        output.writeShort(NANO_PORT)
        output.flush()
        check(input.readUnsignedByte() == 5 && input.readUnsignedByte() == 0)
        check(input.readUnsignedByte() == 0)
        when (input.readUnsignedByte()) {
            1 -> input.readFully(ByteArray(4))
            4 -> input.readFully(ByteArray(16))
            3 -> input.readFully(ByteArray(input.readUnsignedByte()))
            else -> error("Invalid proxy response")
        }
        input.readUnsignedShort()
        val request = buildString {
            append("$method $path HTTP/1.1\r\n")
            append("Host: 100.68.249.56\r\n")
            append("Connection: close\r\n")
            if (method == "POST") append("Content-Length: 0\r\n")
            append("\r\n")
        }
        output.write(request.toByteArray(StandardCharsets.US_ASCII))
        output.flush()

        fun readLine(): String {
            val bytes = ArrayList<Byte>()
            while (bytes.size < 4_096) {
                val next = input.read()
                check(next >= 0) { "Truncated HTTP response" }
                if (next == 10) {
                    return bytes.toByteArray().toString(StandardCharsets.US_ASCII).trimEnd('\r')
                }
                bytes.add(next.toByte())
            }
            error("HTTP header too large")
        }

        val status = readLine()
        val statusParts = status.split(' ', limit = 3)
        check(statusParts.size == 3 && statusParts[0] in setOf("HTTP/1.0", "HTTP/1.1"))
        var length: Int? = null
        var headerBytes = status.length
        while (true) {
            val header = readLine()
            headerBytes += header.length + 2
            check(headerBytes <= 16_384)
            if (header.isEmpty()) break
            val parts = header.split(':', limit = 2)
            check(parts.size == 2)
            when (parts[0].trim().lowercase()) {
                "content-length" -> {
                    check(length == null)
                    length = parts[1].trim().toInt()
                }
                "transfer-encoding" -> error("Unsupported transfer encoding")
            }
        }
        val bodySize = checkNotNull(length)
        check(bodySize in 1..65_536)
        val body = ByteArray(bodySize).also(input::readFully).toString(StandardCharsets.UTF_8)
        return statusParts[1].toInt() to body
    }
}

internal fun readNanoStatus(port: Int, password: String): String {
    val (status, body) = requestNano(port, password, "GET", "/status")
    check(status == 200) { "Nano status returned HTTP $status" }
    return body
}

internal fun sendNanoSessionCommand(port: Int, password: String, command: String): Boolean {
    if (command != "start" && command != "stop") return false
    repeat(if (command == "stop") 2 else 1) { attempt ->
        try {
            val (status, body) = requestNano(port, password, "POST", "/session/$command")
            if (status == 200 && confirmsNanoSessionCommand(command, body)) return true
        } catch (_: Exception) {
            if (command != "stop" || attempt == 1) return false
        }
        if (command == "stop" && attempt == 0) Thread.sleep(250)
    }
    return false
}

internal object EmbeddedTailnetControl {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    var status by mutableStateOf("Not started")
        private set
    var loginUrl by mutableStateOf<String?>(null)
        private set
    var job by mutableStateOf<Job?>(null)
        private set

    fun start(context: Context) {
        if (job != null) return
        val appContext = context.applicationContext
        job = scope.launch(start = CoroutineStart.LAZY) {
            var node: Node? = null
            var callback: ConnectivityManager.NetworkCallback? = null
            var nanoAccess: EmbeddedNanoAccess? = null
            val manager = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            try {
                status = "Starting"
                loginUrl = null
                val defaultNetwork = manager.activeNetwork
                val defaultCapabilities = defaultNetwork?.let(manager::getNetworkCapabilities)
                if (defaultCapabilities?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) {
                    status = "Exclude BIG IRL from the VPN first"
                    return@launch
                }
                val random = ByteArray(32).also { SecureRandom().nextBytes(it) }
                val password = random.joinToString("") { "%02x".format(it.toInt() and 0xff) }
                withContext(Dispatchers.IO) {
                    node = Tsnet.start(
                        appContext.noBackupFilesDir.resolve("debug-tailnet").absolutePath,
                        "bigirl-debug-control", "", PROXY_USER, password,
                        object : Listener { override fun changed() = Unit },
                    )
                }
                val activeNode = checkNotNull(node)
                val proxyPort = activeNode.proxyPort().toInt()
                val access = EmbeddedNanoAccess(
                    readStatus = { readNanoStatus(proxyPort, password) },
                    sendSessionCommand = { command ->
                        sendNanoSessionCommand(proxyPort, password, command)
                    },
                )
                nanoAccess = access
                val networkCallback = object : ConnectivityManager.NetworkCallback() {
                    override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) {
                        if (manager.activeNetwork != network) return
                        val gateway = properties.routes.firstOrNull {
                            it.isDefaultRoute && it.hasGateway()
                        }?.gateway?.hostAddress.orEmpty()
                        runCatching { activeNode.networkChanged(properties.interfaceName.orEmpty(), gateway) }
                    }

                    override fun onLost(network: Network) {
                        if (manager.activeNetwork == null) {
                            runCatching { activeNode.networkChanged("", "") }
                        }
                    }
                }
                manager.registerDefaultNetworkCallback(networkCallback)
                callback = networkCallback
                while (isActive) {
                    val info = withContext(Dispatchers.IO) { JSONObject(activeNode.status()) }
                    val state = info.optString("state", "Unknown")
                    loginUrl = info.optString("authUrl").takeIf { value ->
                        val uri = Uri.parse(value)
                        uri.scheme == "https" && uri.host == "login.tailscale.com"
                    }
                    status = if (state == "Running") {
                        EmbeddedNanoStatus.register(access)
                        val reached = withContext(Dispatchers.IO) {
                            runCatching { JSONObject(access.readStatus()); true }.getOrDefault(false)
                        }
                        if (reached) "Nano reachable privately" else "Connected; Nano not reachable"
                    } else {
                        EmbeddedNanoStatus.unregister(access)
                        state
                    }
                    delay(5_000)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                status = "Experiment stopped: ${error.javaClass.simpleName}"
            } finally {
                nanoAccess?.let(EmbeddedNanoStatus::unregister)
                callback?.let { runCatching { manager.unregisterNetworkCallback(it) } }
                node?.let { active ->
                    withContext(NonCancellable + Dispatchers.IO) {
                        runCatching { active.close() }
                    }
                }
                loginUrl = null
                if (status == "Stopping") status = "Not started"
                job = null
            }
        }
        job?.start()
    }

    fun stop() {
        status = "Stopping"
        job?.cancel()
    }
}

@Composable
internal fun EmbeddedTailnetProbePanel() {
    val context = LocalContext.current
    val control = EmbeddedTailnetControl
    LaunchedEffect(Unit) {
        control.start(context)
    }
    Column {
        Text("Private control experiment: ${control.status}")
        if (control.job == null) {
            Button(onClick = { control.start(context) }) { Text("Start private control experiment") }
        } else {
            Button(onClick = { control.stop() }) { Text("Stop private control experiment") }
        }
        control.loginUrl?.let { url ->
            Button(onClick = {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            }) { Text("Approve debug device in Tailscale") }
        }
    }
}
