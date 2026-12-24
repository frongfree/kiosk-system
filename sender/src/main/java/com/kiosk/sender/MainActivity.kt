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

data class ReceiverItem(val ip: String, var name: String = "Receiver")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SenderScreen() {
    val context = LocalContext.current
    var receivers by remember { mutableStateOf(listOf<ReceiverItem>()) }
    var selectedReceiver by remember { mutableStateOf<ReceiverItem?>(null) }

    var contentType by remember { mutableStateOf("TEXT") } // TEXT, IMAGE, VIDEO, AUDIO, RESET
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
            val ip = result.contents.trim()
            if (ip.isNotEmpty() && receivers.none { it.ip == ip }) {
                val newList = receivers.toMutableList()
                val newItem = ReceiverItem(ip, "Receiver #${newList.size + 1}")
                newList.add(newItem)
                receivers = newList
                selectedReceiver = newItem
                statusMessage = "Connected: $ip"
            } else if (receivers.any { it.ip == ip }) {
                selectedReceiver = receivers.first { it.ip == ip }
                statusMessage = "Selected: $ip"
            }
        }
    }

    fun triggerScan() {
        val options = ScanOptions().apply {
            setDesiredBarcodeFormats(ScanOptions.QR_CODE)
            setPrompt("Scan Receiver QR Code")
            setCameraId(0)
            setBeepEnabled(true)
            setOrientationLocked(true)
            setBarcodeImageEnabled(false)
        }
        qrScanLauncher.launch(options)
    }

    fun sendPayload(commandType: String = contentType) {
        val target = selectedReceiver
        if (target == null) {
            statusMessage = "Please scan a receiver first!"
            return
        }
        isSending = true
        statusMessage = "Connecting to ${target.ip}:8888..."

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val socket = Socket()
                socket.connect(InetSocketAddress(target.ip, 8888), 2500)
                val output = DataOutputStream(socket.getOutputStream())
                val input = DataInputStream(socket.getInputStream())

                output.writeInt(0x4B494F53) // "KIOS"
                output.writeUTF(commandType)
                output.writeInt(android.graphics.Color.parseColor(bgHex))
                output.writeInt(android.graphics.Color.parseColor(fgHex))
                output.writeUTF(textContent)

                val bytesToSend: ByteArray
                if (commandType == "TEXT" || commandType == "RESET") {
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
                        if (commandType == "RESET") {
                            // Clear Sender cache / state for this receiver
                            val updatedList = receivers.filter { it.ip != target.ip }
                            receivers = updatedList
                            selectedReceiver = updatedList.firstOrNull()
                            selectedFileUri = null
                            statusMessage = "Receiver reset & cleared from Sender list."
                        } else {
                            statusMessage = "Success! Data sent and confirmed."
                        }
                    } else {
                        statusMessage = "Failed: ACK not received."
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    isSending = false
                    statusMessage = "Connection Refused / Timeout. Check Receiver."
                }
            }
        }
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text("Kiosk Multi-Receiver Sender") }) }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Fast Scan Banner & Receiver List
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Receivers (${receivers.size})", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Button(
                    onClick = { triggerScan() },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                ) {
                    Text("⚡ FAST SCAN QR", fontWeight = FontWeight.Bold)
                }
            }

            if (receivers.isEmpty()) {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { triggerScan() },
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Box(modifier = Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) {
                        Text("Tap here or 'FAST SCAN QR' to connect receiver", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Medium)
                    }
                }
            } else {
                LazyColumn(modifier = Modifier.height(100.dp)) {
                    items(receivers) { rec ->
                        val isSelected = selectedReceiver == rec
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 2.dp)
                                .clickable { selectedReceiver = rec },
                            colors = CardDefaults.cardColors(
                                containerColor = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant
                            )
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(text = "${rec.name} (${rec.ip})", fontWeight = FontWeight.Medium, fontSize = 14.sp)
                                if (isSelected) {
                                    Text("ACTIVE", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
            }

            HorizontalDivider()

            Text("Select Content Type", fontWeight = FontWeight.Bold, fontSize = 16.sp)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("TEXT", "IMAGE", "VIDEO", "AUDIO").forEach { type ->
                    Button(
                        onClick = { contentType = type },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (contentType == type) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondaryContainer
                        ),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(type, fontSize = 11.sp)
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
                        OutlinedTextField(value = bgHex, onValueChange = { bgHex = it }, label = { Text("Bg Hex (#000000)") }, modifier = Modifier.weight(1f))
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

            Text("Status: $statusMessage", color = MaterialTheme.colorScheme.secondary, fontWeight = FontWeight.Bold, fontSize = 13.sp)

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { sendPayload("RESET") },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.weight(1f).height(48.dp)
                ) {
                    Text("STOP / RESET", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                }

                Button(
                    onClick = { sendPayload(contentType) },
                    enabled = !isSending,
                    modifier = Modifier.weight(1.5f).height(48.dp)
                ) {
                    Text(if (isSending) "Sending..." else "PUSH TO TARGET", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
