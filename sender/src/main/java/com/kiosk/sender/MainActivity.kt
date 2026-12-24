package com.kiosk.sender

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.*
import java.io.*
import java.net.InetSocketAddress
import java.net.Socket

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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SenderScreen() {
    val context = LocalContext.current
    var receiverIp by remember { mutableStateOf("") }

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

    val qrScanLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
        if (result.contents != null) {
            receiverIp = result.contents
            statusMessage = "Connected to Receiver IP: $receiverIp"
        }
    }

    fun sendPayload() {
        if (receiverIp.isBlank()) {
            statusMessage = "Please scan Receiver QR code first!"
            return
        }
        isSending = true
        statusMessage = "Connecting to $receiverIp:8888..."

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val socket = Socket()
                socket.connect(InetSocketAddress(receiverIp.trim(), 8888), 3000)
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
        topBar = { TopAppBar(title = { Text("Kiosk Sender (QR Connect)") }) }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Section 1: QR Scan Connection
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Receiver Target IP", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(if (receiverIp.isBlank()) "Not Connected" else receiverIp, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    Spacer(modifier = Modifier.height(8.dp))
                    Button(onClick = {
                        val options = ScanOptions().apply {
                            setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                            setPrompt("Scan Receiver QR Code")
                            setCameraId(0)
                            setBeepEnabled(true)
                            setOrientationLocked(false)
                        }
                        qrScanLauncher.launch(options)
                    }, modifier = Modifier.fillMaxWidth()) {
                        Text("📷 SCAN RECEIVER QR CODE")
                    }
                }
            }

            HorizontalDivider()

            // Section 2: Content Type Selection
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

            // Section 3: Content Inputs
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
