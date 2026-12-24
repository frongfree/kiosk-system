package com.kiosk.receiver

import android.content.Context
import android.graphics.Bitmap
import android.net.wifi.WifiManager
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.*
import java.io.*
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket

class MainActivity : ComponentActivity() {
    private var serverJob: Job? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    var currentContent by mutableStateOf<DisplayContent?>(null)
    var localIpAddress by mutableStateOf("127.0.0.1")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        multicastLock = wifiManager.createMulticastLock("kiosk_receiver_lock").apply {
            setReferenceCounted(true)
            acquire()
        }

        localIpAddress = getDeviceIpAddress() ?: "127.0.0.1"
        currentContent = loadLatestCache()
        startServer()

        setContent {
            MaterialTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = Color.Black
                ) {
                    ReceiverMainScreen(content = currentContent, ip = localIpAddress)
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        serverJob?.cancel()
        try { multicastLock?.release() } catch (_: Exception) {}
    }

    private fun getDeviceIpAddress(): String? {
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val intf = interfaces.nextElement()
                val addrs = intf.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (!addr.isLoopbackAddress && addr is java.net.Inet4Address) {
                        return addr.hostAddress
                    }
                }
            }
        } catch (_: Exception) {}
        return null
    }

    private fun startServer() {
        serverJob = CoroutineScope(Dispatchers.IO).launch {
            try {
                val serverSocket = ServerSocket(8888)
                while (isActive) {
                    val client = serverSocket.accept()
                    launch { handleClient(client) }
                }
            } catch (_: Exception) {}
        }
    }

    private suspend fun handleClient(socket: Socket) {
        try {
            val input = DataInputStream(socket.getInputStream())
            val output = DataOutputStream(socket.getOutputStream())

            val magic = input.readInt()
            if (magic != 0x4B494F53) {
                socket.close()
                return
            }

            val type = input.readUTF()
            val bgColor = input.readInt()
            val fgColor = input.readInt()
            val textContent = input.readUTF()
            val totalChunks = input.readInt()
            input.readLong()

            // If command is RESET / STOP
            if (type == "RESET") {
                // Clear cache files
                try {
                    File(cacheDir, "metadata.txt").delete()
                    File(cacheDir, "current_media.jpg").delete()
                    File(cacheDir, "current_media.mp4").delete()
                    File(cacheDir, "current_media.mp3").delete()
                    File(cacheDir, "current_media.dat").delete()
                } catch (_: Exception) {}

                withContext(Dispatchers.Main) {
                    currentContent = null
                }

                output.writeUTF("ACK_OK")
                output.flush()
                socket.close()
                return
            }

            val tempFile = File(cacheDir, "incoming.tmp")
            val fos = FileOutputStream(tempFile)

            var receivedChunks = 0
            for (i in 0 until totalChunks) {
                input.readInt()
                val chunkSize = input.readInt()
                val chunkData = ByteArray(chunkSize)
                input.readFully(chunkData)
                fos.write(chunkData)
                receivedChunks++
            }
            fos.close()

            if (receivedChunks == totalChunks) {
                val extension = when (type) {
                    "IMAGE" -> ".jpg"
                    "VIDEO" -> ".mp4"
                    "AUDIO" -> ".mp3"
                    else -> ".dat"
                }
                val finalFile = File(cacheDir, "current_media$extension")
                if (finalFile.exists()) finalFile.delete()
                tempFile.renameTo(finalFile)

                val metaFile = File(cacheDir, "metadata.txt")
                metaFile.writeText("$type|$bgColor|$fgColor|$textContent|${finalFile.absolutePath}")

                val newContent = DisplayContent(type, bgColor, fgColor, textContent, finalFile.absolutePath)
                withContext(Dispatchers.Main) {
                    currentContent = newContent
                }

                output.writeUTF("ACK_OK")
                output.flush()
            } else {
                output.writeUTF("ACK_FAIL")
                output.flush()
            }
            socket.close()
        } catch (_: Exception) {
            try { socket.close() } catch (_: Exception) {}
        }
    }

    private fun loadLatestCache(): DisplayContent? {
        try {
            val metaFile = File(cacheDir, "metadata.txt")
            if (!metaFile.exists()) return null
            val parts = metaFile.readText().split("|")
            if (parts.size >= 5) {
                val file = File(parts[4])
                if (file.exists()) {
                    return DisplayContent(parts[0], parts[1].toInt(), parts[2].toInt(), parts[3], parts[4])
                }
            }
        } catch (_: Exception) {}
        return null
    }
}

data class DisplayContent(
    val type: String,
    val bgColor: Int,
    val fgColor: Int,
    val text: String,
    val filePath: String
)

@Composable
fun ReceiverMainScreen(content: DisplayContent?, ip: String) {
    if (content == null) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.DarkGray),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Kiosk Receiver", color = Color.White, fontSize = 32.sp, fontWeight = FontWeight.Bold)
                Spacer(modifier = Modifier.height(8.dp))
                Text("Scan this QR with Kiosk Sender", color = Color.Yellow, fontSize = 18.sp)
                Spacer(modifier = Modifier.height(24.dp))
                
                val qrBitmap = remember(ip) { generateQRCode(ip, 500, 500) }
                if (qrBitmap != null) {
                    Image(
                        bitmap = qrBitmap.asImageBitmap(),
                        contentDescription = "Receiver QR",
                        modifier = Modifier.size(250.dp)
                    )
                }
                Spacer(modifier = Modifier.height(16.dp))
                Text("IP: $ip : 8888", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Medium)
            }
        }
    } else {
        DisplayScreen(content = content)
    }
}

fun generateQRCode(text: String, width: Int, height: Int): Bitmap? {
    try {
        val bitMatrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, width, height)
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.RGB_565)
        for (x in 0 until width) {
            for (y in 0 until height) {
                bmp.setPixel(x, y, if (bitMatrix[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
            }
        }
        return bmp
    } catch (_: Exception) {}
    return null
}

@Composable
fun DisplayScreen(content: DisplayContent) {
    val context = LocalContext.current
    val bg = Color(content.bgColor)
    val fg = Color(content.fgColor)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(bg),
        contentAlignment = Alignment.Center
    ) {
        when (content.type) {
            "TEXT" -> {
                Text(
                    text = content.text,
                    color = fg,
                    fontSize = 40.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(32.dp)
                )
            }
            "IMAGE" -> {
                val bitmap = android.graphics.BitmapFactory.decodeFile(content.filePath)
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Text("Error loading image", color = Color.Red)
                }
            }
            "VIDEO" -> {
                val exoPlayer = remember {
                    ExoPlayer.Builder(context).build().apply {
                        setMediaItem(MediaItem.fromUri(android.net.Uri.fromFile(File(content.filePath))))
                        repeatMode = ExoPlayer.REPEAT_MODE_ALL
                        prepare()
                        playWhenReady = true
                    }
                }
                DisposableEffect(Unit) {
                    onDispose { exoPlayer.release() }
                }
                AndroidView(
                    factory = {
                        PlayerView(it).apply {
                            player = exoPlayer
                            useController = false
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }
            "AUDIO" -> {
                val exoPlayer = remember {
                    ExoPlayer.Builder(context).build().apply {
                        setMediaItem(MediaItem.fromUri(android.net.Uri.fromFile(File(content.filePath))))
                        prepare()
                        playWhenReady = true
                    }
                }
                DisposableEffect(Unit) {
                    onDispose { exoPlayer.release() }
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("🔊 Playing Audio...", color = fg, fontSize = 32.sp, fontWeight = FontWeight.Bold)
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(content.text, color = fg, fontSize = 18.sp)
                }
            }
        }
    }
}
