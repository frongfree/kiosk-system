package com.kiosk.receiver

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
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
import kotlinx.coroutines.*
import java.io.*
import java.net.ServerSocket
import java.net.Socket

class MainActivity : ComponentActivity() {
    private var serverJob: Job? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    var currentContent by mutableStateOf<DisplayContent?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        multicastLock = wifiManager.createMulticastLock("kiosk_receiver_lock").apply {
            setReferenceCounted(true)
            acquire()
        }

        currentContent = loadLatestCache()
        startServer()

        setContent {
            MaterialTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = Color.Black
                ) {
                    DisplayScreen(content = currentContent)
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        serverJob?.cancel()
        try { multicastLock?.release() } catch (_: Exception) {}
    }

    private fun startServer() {
        serverJob = CoroutineScope(Dispatchers.IO).launch {
            launch {
                try {
                    val socket = java.net.DatagramSocket(8889)
                    val buffer = ByteArray(256)
                    while (isActive) {
                        val packet = java.net.DatagramPacket(buffer, buffer.size)
                        socket.receive(packet)
                        val msg = String(packet.data, 0, packet.length)
                        if (msg == "DISCOVER_KIOSK_REQUEST") {
                            val response = "KIOSK_ACK:${android.os.Build.MODEL}".toByteArray()
                            val respPacket = java.net.DatagramPacket(
                                response, response.size,
                                packet.address, packet.port
                            )
                            socket.send(respPacket)
                        }
                    }
                } catch (_: Exception) {}
            }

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
fun DisplayScreen(content: DisplayContent?) {
    val context = LocalContext.current
    val bg = if (content != null) Color(content.bgColor) else Color.DarkGray
    val fg = if (content != null) Color(content.fgColor) else Color.White

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(bg),
        contentAlignment = Alignment.Center
    ) {
        if (content == null) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Kiosk Receiver Ready", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Bold)
                Spacer(modifier = Modifier.height(8.dp))
                Text("Waiting for sender connection in LAN...", color = Color.LightGray, fontSize = 16.sp)
            }
        } else {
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
                        androidx.compose.foundation.Image(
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
}
