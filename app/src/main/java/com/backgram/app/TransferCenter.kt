package com.backgram.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.backgram.app.transfer.TransferChunkStatus
import com.backgram.app.transfer.TransferDirection
import com.backgram.app.transfer.TransferSession
import com.backgram.app.transfer.TransferStatus

private val TransferMint = Color(0xFF8CE0B5)
private val TransferMuted = Color(0xFFA6B5AE)

@Composable
fun TransferCenter(
    sessions: List<TransferSession>,
    onRetry: (String) -> Unit,
    onCancel: (String) -> Unit,
    onRefresh: () -> Unit,
) {
    Surface(color = Color(0xFF1A2521), shape = RoundedCornerShape(22.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()) {
                Column {
                    Text("TRANSFER CENTER", color = TransferMint, fontSize = 11.sp)
                    Text("${sessions.size} saved transfer(s)", color = Color.White, fontSize = 17.sp)
                }
                TextButton(onClick = onRefresh) { Text("Refresh") }
            }
            if (sessions.isEmpty()) {
                Text("No transfers yet. Upload or download a file to see its progress here.",
                    color = TransferMuted, fontSize = 12.sp)
            } else {
                sessions.forEach { session ->
                    val doneBytes = session.chunks.filter { it.status == TransferChunkStatus.COMPLETED }
                        .sumOf { it.sizeBytes }
                    val progress = if (session.sizeBytes == 0L) {
                        if (session.status == TransferStatus.COMPLETED) 1f else 0f
                    } else (doneBytes.toDouble() / session.sizeBytes.toDouble()).toFloat().coerceIn(0f, 1f)
                    Column(
                        Modifier.fillMaxWidth().background(Color(0xFF101916), RoundedCornerShape(14.dp)).padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()) {
                            Text(session.displayName, color = Color.White, fontSize = 13.sp,
                                modifier = Modifier.weight(1f))
                            Text(if (session.direction == TransferDirection.UPLOAD) "UPLOAD" else "DOWNLOAD",
                                color = TransferMint, fontSize = 9.sp)
                        }
                        Text(
                            "${session.status.name} · ${session.completedChunkCount}/${session.chunks.size} chunks · ${(progress * 100).toInt()}%",
                            color = TransferMuted, fontSize = 11.sp
                        )
                        LinearProgressIndicator(
                            progress = { progress },
                            modifier = Modifier.fillMaxWidth(),
                            color = TransferMint,
                            trackColor = Color(0xFF35443D)
                        )
                        session.lastError?.let {
                            Text(it, color = Color(0xFFFF9B91), fontSize = 10.sp)
                        }
                        Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                            if (session.status == TransferStatus.FAILED || session.status == TransferStatus.PAUSED) {
                                TextButton(onClick = { onRetry(session.id) }) { Text("Run in background") }
                            }
                            if (session.status == TransferStatus.RUNNING || session.status == TransferStatus.PENDING) {
                                TextButton(onClick = { onCancel(session.id) }) { Text("Cancel") }
                            }
                        }
                    }
                }
            }
        }
    }
}
