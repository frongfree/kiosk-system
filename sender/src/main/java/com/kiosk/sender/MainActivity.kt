package com.kiosk.sender

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import java.io.*
import java.net.*

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    SenderScreen()
                }
            }
        }
    }
}

data class ReceiverDevice(val ip: String, val name: String)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SenderScreen() {
    val context = LocalContext.current
    var devices by remember { mutableStateOf(listOf<ReceiverDevice>()) }
    var selectedDevice by remember { mutableStateOf<ReceiverDevice?>(null) }
    var isScanning by remember { mutableStateOf(false) }

    var contentType by remember { mutableStateOf("TEXT") } // TEXT, IMAGE, VIDEO, AUDIO
    var textContent by remember { mutableStateOf("สวัสดี Kiosk System") }
    var bgHex by remember { mutableStateOf("#000000") }
    var fgHex by remember { mutableStateOf("#FFFFFF") }
    var selectedFileUri by remember { mutableStateOf<Uri?>(null) }

    var statusMessage by remember { mutableStateOf("Ready") }
    var isSending by remember { mutableStateOf(false) }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) selectedFileUri = uri
    }

    fun scanDevices() {
        isScanning = true
        devices = emptyList()
        statusMessage = "Scanning LAN for Kiosk Receivers..."
        CoroutineScope(Dispatchers.IO).launch {
            val found = mutableListOf<ReceiverDevice>()
            try {
                val socket = DatagramSocket().apply {
                    broadcast = true
                    soTimeout = 2000
                }
                val data = "DISCOVER_KIOSK_REQUEST".toByteArray()
                val packet = DatagramPacket(data, data.size, InetAddress.getByName("255.255.255.255"), 8889)
                socket.send(packet)

                val buffer = ByteArray(256)
                val respPacket = DatagramPacket(buffer, buffer.size)
                val startTime = System.currentTimeMillis()
                while (System.currentTimeMillis() - startTime < 2000) {
                    try {
                        socket.receive(respPacket)
                        val msg = String(respPacket.data, 0, respPacket.length)
                        if (msg.startsWith("KIOSK_ACK")) {
                            val name = msg.substringAfter(":")
                            val ip = respPacket.address.hostAddress ?: ""
                            if (ip.isNotEmpty() && found.none { it.ip == ip }) {
                                found.add(ReceiverDevice(ip, name))
                            }
                        }
                    } catch (_: SocketTimeoutException) {}
                }
                socket.close()
            } catch (e: Exception) {
                e.printStackTrace()
            }
            withContext(Dispatchers.Main) {
                devices = found
                isScanning = false
                statusMessage = if (found.isNotEmpty()) "Found ${found.size} receiver(s)" else "No receivers found via UDP"
            }
        }
    }

    fun sendPayload() {
        val dev = selectedDevice
        if (dev == null) {
            statusMessage = "Please select a receiver first!"
            return
        }
        isSending = true
        statusMessage = "Connecting & sending chunks..."

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val socket = Socket()
                socket.connect(InetSocketAddress(dev.ip, 8888), 3000)
                val output = DataOutputStream(socket.getOutputStream())
                val input = DataInputStream(socket.getInputStream())

                output.writeInt(0x4B494F53) // "KIOS"
                output.writeUTF(contentType)
                output.writeInt(android.graphics.Color.parseColor(bgHex))
                output.writeInt(android.graphics.Color.parseColor(fgHex))
                output.writeUTF(textContent)

                val bytesToSend: ByteArray
                if (contentType == "TEXT") {
                    bytesToSend = ByteArray(0)
                } else {
                    val uri = selectedFileUri
                    if (uri != null) {
                        val inputStream = context.contentResolver.openInputStream(uri)
                        bytesToSend = inputStream?.readBytes() ?: ByteArray(0)
                        inputStream?.close()
                    } else {
                        bytesToSend = ByteArray(0)
                    }
                }

                val chunkSize = 64 * 1024 // 64 KB chunks
                val totalChunks = if (bytesToSend.isEmpty()) 0 else (bytesToSend.size + chunkSize - 1) / chunkSize
                output.writeInt(totalChunks)
                output.writeLong(bytesToSend.size.toLong())

                var offset = 0
                for (i in 0 until totalChunks) {
                    val length = minOf(chunkSize, bytesToSend.size - offset)
                    output.writeInt(i)
                    output.writeInt(length)
                    output.write(bytesToSend, offset, length)
                    output.flush()
                    offset += length
                }

                val response = input.readUTF()
                socket.close()

                withContext(Dispatchers.Main) {
                    isSending = false
                    if (response == "ACK_OK") {
                        statusMessage = "Success! Data sent and confirmed."
                    } else {
                        statusMessage = "Failed: ACK not received properly."
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    isSending = false
                    statusMessage = "Error: ${e.localizedMessage}"
                }
            }
        }
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text("Kiosk Sender Control") }) }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Receiver Devices", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                Button(onClick = { scanDevices() }, enabled = !isScanning) {
                    Text(if (isScanning) "Scanning..." else "Scan LAN")
                }
            }

            if (devices.isEmpty()) {
                Text("No devices found. Ensure both are on the same Wi-Fi.", color = Color.Gray, fontSize = 14.sp)
            } else {
                LazyColumn(modifier = Modifier.height(100.dp)) {
                    items(devices) { dev ->
                        val isSelected = selectedDevice == dev
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp)
                                .clickable { selectedDevice = dev },
                            colors = CardDefaults.cardColors(
                                containerColor = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant
                            )
                        ) {
                            Text(text = "${dev.name} (${dev.ip})", modifier = Modifier.padding(12.dp), fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }

            selectedDevice?.let {
                Text("Selected: ${it.name} [${it.ip}]", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
            }

            Divider()

            Text("Select Content Type", fontWeight = FontWeight.Bold, fontSize = 18.sp)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("TEXT", "IMAGE", "VIDEO", "AUDIO").forEach { type ->
                    Button(
                        onClick = { contentType = type },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (contentType == type) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondaryContainer
                        ),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(type, fontSize = 12.sp)
                    }
                }
            }

            when (contentType) {
                "TEXT" -> {
                    OutlinedTextField(
                        value = textContent,
                        onValueChange = { textContent = it },
                        label = { Text("Display Text / Message") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(value = bgHex, onValueChange = { bgHex = it }, label = { Text("Background Hex (#000000)") }, modifier = Modifier.weight(1f))
                        OutlinedTextField(value = fgHex, onValueChange = { fgHex = it }, label = { Text("Text Hex (#FFFFFF)") }, modifier = Modifier.weight(1f))
                    }
                }
                "IMAGE", "VIDEO", "AUDIO" -> {
                    val btnText = if (selectedFileUri == null) "Choose $contentType File" else "File Selected ✓"
                    Button(onClick = {
                        val mime = when (contentType) {
                            "IMAGE" -> "image/*"
                            "VIDEO" -> "video/*"
                            else -> "audio/*"
                        }
                        filePicker.launch(mime)
                    }) {
                        Text(btnText)
                    }
                    OutlinedTextField(
                        value = textContent,
                        onValueChange = { textContent = it },
                        label = { Text("Optional caption / Title") },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            Spacer(modifier = Modifier.weight(1f))

            Text("Status: $statusMessage", color = MaterialTheme.colorScheme.secondary, fontWeight = FontWeight.Bold)

            Button(
                onClick = { sendPayload() },
                enabled = !isSending,
                modifier = Modifier.fillMaxWidth().height(50.dp)
            ) {
                Text(if (isSending) "Sending Chunks..." else "PUSH TO KIOSK RECEIVER", fontSize = 16.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}
