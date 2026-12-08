package com.backgram.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Ink = Color(0xFF101916)
private val Panel = Color(0xFF1A2521)
private val Mint = Color(0xFF8CE0B5)
private val Muted = Color(0xFFA6B5AE)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { BackgramApp() } }
    }
}

@Composable
private fun BackgramApp() {
    Surface(modifier = Modifier.fillMaxSize(), color = Ink) {
        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 28.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier.size(42.dp).background(Mint, RoundedCornerShape(14.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("B", color = Ink, fontSize = 25.sp, fontWeight = FontWeight.Black)
                    }
                    Text(
                        "BACKGRAM",
                        modifier = Modifier.padding(start = 12.dp),
                        color = Color.White,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 2.sp
                    )
                }
                Spacer(Modifier.height(64.dp))
                Text(
                    "Your files.\nOne connected space.",
                    color = Color.White,
                    fontSize = 38.sp,
                    lineHeight = 45.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(16.dp))
                Text(
                    "A full file manager with a Telegram-backed cloud library. Browse locally, organize your files, and keep a recoverable cloud catalogue.",
                    color = Muted,
                    fontSize = 15.sp,
                    lineHeight = 24.sp
                )
                Spacer(Modifier.height(36.dp))
                Surface(color = Panel, shape = RoundedCornerShape(22.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(20.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(9.dp).background(Mint, CircleShape))
                            Text(
                                "BUILD IN PROGRESS",
                                modifier = Modifier.padding(start = 9.dp),
                                color = Mint,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.4.sp
                            )
                        }
                        Spacer(Modifier.height(14.dp))
                        Text(
                            "Telegram connection is the first milestone.",
                            color = Color.White,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(Modifier.height(7.dp))
                        Text(
                            "The sign-in screen will use Telegram's native TDLib authorization flow. No fake login or simulated cloud connection is used.",
                            color = Muted,
                            fontSize = 13.sp,
                            lineHeight = 20.sp
                        )
                    }
                }
            }
            Column {
                Text("ANDROID • PRIVATE CLOUD LIBRARY", color = Muted, fontSize = 10.sp, letterSpacing = 1.5.sp)
                Spacer(Modifier.height(8.dp))
                Text("A careful start. Built for reliable recovery.", color = Color.White.copy(alpha = 0.82f), fontSize = 13.sp)
            }
        }
    }
}
