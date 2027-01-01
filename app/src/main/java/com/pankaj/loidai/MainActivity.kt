package com.pankaj.loidai

import android.Manifest
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.*

class MainActivity : ComponentActivity() {
    private var tts: TextToSpeech? = null
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tts = TextToSpeech(this) { if (it == TextToSpeech.SUCCESS) tts?.language = Locale("hi", "IN") }
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                LoidAppUI(
                    onSpeak = { tts?.speak(it, TextToSpeech.QUEUE_FLUSH, null, "LOID") },
                    onStopSpeak = { tts?.stop() },
                    onOpenAcc = { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }, onOpenNotif = { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
                )
            }
        }
    }
    override fun onDestroy() { tts?.shutdown(); super.onDestroy() }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LoidAppUI(onSpeak: (String) -> Unit, onStopSpeak: () -> Unit, onOpenAcc: () -> Unit, onOpenNotif: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = remember { BrainEngine.getPrefs(ctx) }
    val scope = rememberCoroutineScope()

    var tab by remember { mutableIntStateOf(0) }
    var snapOn by remember { mutableStateOf(prefs.getBoolean("snap_on", false)) }
    var instaOn by remember { mutableStateOf(prefs.getBoolean("insta_on", false)) }
    var replyMode by remember { mutableStateOf(prefs.getString("reply_mode", "Normal") ?: "Normal") }
    var blockIds by remember { mutableStateOf(prefs.getString("block_ids", "") ?: "") }
    var status by remember { mutableStateOf("Tap Mic to talk to Loid") }
    var listening by remember { mutableStateOf(false) }

    var apiKey by remember { mutableStateOf(prefs.getString("api_key", "") ?: "") }
    var gfIds by remember { mutableStateOf(prefs.getString("gf_ids", "my bby,snehaa,ross._exe_,uhh_h0lic,hemaaa") ?: "") }
    var gfPrompt by remember { mutableStateOf(prefs.getString("gf_prompt", "") ?: "") }
    var friendPrompt by remember { mutableStateOf(prefs.getString("friend_prompt", "") ?: "") }

    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}

    fun startVoice() {
        perm.launch(Manifest.permission.RECORD_AUDIO)
        onStopSpeak()
        val sr = SpeechRecognizer.createSpeechRecognizer(ctx)
        val it = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
        }
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(b: Bundle?) { listening = true; status = "🎙️ Loid sun raha hai..." }
            override fun onResults(r: Bundle?) {
                listening = false
                val txt = r?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull() ?: ""
                status = "You: $txt"
                val low = txt.lowercase()
                if ("stop" in low || "chup" in low) { onStopSpeak(); return }
                if ("snap" in low && "on" in low) { snapOn = true; prefs.edit().putBoolean("snap_on", true).apply(); BrainEngine.addLog("🎙️ Snap ON"); return }
                if ("insta" in low && "on" in low) { instaOn = true; prefs.edit().putBoolean("insta_on", true).apply(); BrainEngine.addLog("🎙️ Insta ON"); return }
                scope.launch(Dispatchers.IO) {
                    val ans = BrainEngine.askGroq(ctx, "Pankaj", txt, isVoice = true)
                    withContext(Dispatchers.Main) { if (ans.isNotEmpty()) { status = "Loid: $ans"; onSpeak(ans) } }
                }
            }
            override fun onError(e: Int) { listening = false; status = "Dobara bolein..." }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(v: Float) {}
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(b: Bundle?) {}
            override fun onEvent(t: Int, b: Bundle?) {}
        })
        sr.startListening(it)
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text("⚡ Loid AI Hub", fontWeight = FontWeight.Bold) }) },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(selected = tab == 0, onClick = { tab = 0 }, icon = { Icon(Icons.Default.Dashboard, null) }, label = { Text("Dashboard") })
                NavigationBarItem(selected = tab == 1, onClick = { tab = 1 }, icon = { Icon(Icons.Default.History, null) }, label = { Text("Live Logs") })
                NavigationBarItem(selected = tab == 2, onClick = { tab = 2 }, icon = { Icon(Icons.Default.Tune, null) }, label = { Text("Brain & Edit") })
            }
        }
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize().padding(16.dp)) {
            when (tab) {
                0 -> LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    item {
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("Auto-Reply Engine (Zero MacroDroid)", fontWeight = FontWeight.Bold)
                                val accOn = (Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: "").contains(ctx.packageName)
                                Text(if (accOn) "🟢 Accessibility: ON  |  ${if (apiKey.isNotBlank()) "🟢 API: Ready" else "🔴 API: Missing"}" else "🔴 Accessibility: OFF (Neeche button dabakar ON karein)", style = MaterialTheme.typography.bodySmall)
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    listOf("Normal", "Busy", "Sleep").forEach { md ->
                                        FilterChip(selected = replyMode == md, onClick = { replyMode = md; prefs.edit().putString("reply_mode", md).apply() }, label = { Text(md) })
                                    }
                                }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                    Text("👻 Snapchat Auto-Reply")
                                    Switch(checked = snapOn, onCheckedChange = { snapOn = it; prefs.edit().putBoolean("snap_on", it).apply() })
                                }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                    Text("📸 Instagram Auto-Reply")
                                    Switch(checked = instaOn, onCheckedChange = { instaOn = it; prefs.edit().putBoolean("insta_on", it).apply() })
                                }
                                Button(onClick = onOpenAcc, Modifier.fillMaxWidth()) { Text("1. Enable Accessibility") }
OutlinedButton(onClick = onOpenNotif, Modifier.fillMaxWidth()) { Text("2. Notification Access (Direct Reply)") }
OutlinedButton(onClick = { ctx.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:" + ctx.packageName))) }, Modifier.fillMaxWidth()) { Text("3. Allow Display Over Other Apps") }
                            }
                        }
                    }
                    item {
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("🎙️ Loid Voice Assistant", fontWeight = FontWeight.Bold)
                                Text(status)
                                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Button(onClick = { startVoice() }) { Icon(Icons.Default.Mic, null); Spacer(Modifier.width(6.dp)); Text(if (listening) "Listening..." else "Speak") }
                                    OutlinedButton(onClick = onStopSpeak) { Icon(Icons.Default.Stop, null); Text("Stop") }
                                }
                            }
                        }
                    }
                    item { Text("💬 Live Chats & Replies (${BrainEngine.feeds.size})", fontWeight = FontWeight.Bold) }
                    if (BrainEngine.feeds.isEmpty()) {
                        item { Card(Modifier.fillMaxWidth()) { Text("Abhi koi chat reply nahi gaya hai...", Modifier.padding(14.dp)) } }
                    }
                    items(BrainEngine.feeds) { f ->
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("${if (f.app == "Snap") "👻" else "📸"} ${f.sender}  •  ${f.time}", fontWeight = FontWeight.Bold)
                                Text("📩 Msg: ${f.msg}")
                                Text("🤖 Loid: ${f.reply}", color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
                1 -> LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(BrainEngine.logs) { log -> Card(Modifier.fillMaxWidth()) { Text(log, Modifier.padding(12.dp)) } }
                }
                2 -> Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Live Brain Editor (No Rebuild Needed)", fontWeight = FontWeight.Bold)
                    OutlinedTextField(value = apiKey, onValueChange = { apiKey = it }, label = { Text("Groq API Key") }, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = gfIds, onValueChange = { gfIds = it }, label = { Text("GF / Close Friends IDs") }, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = blockIds, onValueChange = { blockIds = it }, label = { Text("Ignore / Block IDs (No Reply)") }, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = gfPrompt, onValueChange = { gfPrompt = it }, label = { Text("Custom GF Reply Style") }, modifier = Modifier.fillMaxWidth(), minLines = 2)
                    OutlinedTextField(value = friendPrompt, onValueChange = { friendPrompt = it }, label = { Text("Custom Friends Reply Style") }, modifier = Modifier.fillMaxWidth(), minLines = 2)
                    Button(onClick = {
                        val ed = prefs.edit().putString("api_key", apiKey).putString("gf_ids", gfIds).putString("block_ids", blockIds)
                        if (gfPrompt.isNotBlank()) ed.putString("gf_prompt", gfPrompt)
                        if (friendPrompt.isNotBlank()) ed.putString("friend_prompt", friendPrompt)
                        ed.apply()
                        BrainEngine.addLog("💾 Settings & Brain updated!")
                    }, modifier = Modifier.fillMaxWidth()) { Text("Save & Apply Immediately") }
                }
            }
        }
    }
}
