package ir.gymecosystem.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.ktor.client.engine.okhttp.OkHttp
import ir.gymecosystem.client.GymApiClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * GYM ECOSYSTEM member app: discover gyms, log in with phone OTP,
 * see memberships. Shares GymApiClient with the desktop app.
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { App() } }
    }
}

@Composable
fun App() {
    var token by remember { mutableStateOf<String?>(null) }
    val api = remember { GymApiClient("http://10.0.2.2:8080", engine = OkHttp.create()) } // Android emulator -> host loopback
    if (token == null) LoginScreen(api) { token = it }
    else HomeScreen(api, token!!)
}

@Composable
fun LoginScreen(api: GymApiClient, onLoggedIn: (String) -> Unit) {
    var phone by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var step by remember { mutableStateOf(1) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Column(
        Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center) {
        Text("باشگاه‌ها", fontSize = 26.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(24.dp))
        if (step == 1) {
            OutlinedTextField(value = phone, onValueChange = { phone = it },
                label = { Text("شماره موبایل (09xxxxxxxxx)") }, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(12.dp))
            Button(onClick = {
                busy = true
                scope.launch {
                    val ok = withContext(Dispatchers.IO) { api.requestOtp(phone) }
                    busy = false
                    if (ok) step = 2 else error = "شماره نامعتبر است"
                }
            }, enabled = !busy && phone.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
                Text(if (busy) "..." else "دریافت کد تأیید")
            }
        } else {
            OutlinedTextField(value = code, onValueChange = { code = it },
                label = { Text("کد ۶ رقمی") }, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(12.dp))
            Button(onClick = {
                busy = true
                scope.launch {
                    val login = withContext(Dispatchers.IO) { api.verifyOtp(phone, code) }
                    busy = false
                    if (login != null) onLoggedIn(login.token) else error = "کد اشتباه یا منقضی است"
                }
            }, enabled = !busy && code.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
                Text(if (busy) "..." else "ورود")
            }
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = { step = 1 }) { Text("بازگشت") }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(api: GymApiClient, token: String) {
    api.setToken(token)
    var gyms by remember { mutableStateOf(listOf<GymApiClient.GymSummary>()) }
    var memberships by remember { mutableStateOf<List<GymApiClient.MembershipStatus>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        try {
            gyms = withContext(Dispatchers.IO) { api.gyms() }
            memberships = withContext(Dispatchers.IO) { api.myMemberships() }
        } catch (e: Exception) { error = e.message }
    }
    Scaffold(topBar = { TopAppBar(title = { Text("باشگاه‌ها") }) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(16.dp)) {
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Text("باشگاه‌های فعال", fontWeight = FontWeight.Bold, fontSize = 16.sp)
            Spacer(Modifier.height(8.dp))
            LazyColumn {
                items(gyms) { g ->
                    Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Column(Modifier.padding(12.dp)) {
                            Text(g.name, fontWeight = FontWeight.Bold)
                            Text("${g.city ?: ""} — ${g.address ?: ""}", fontSize = 12.sp)
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            Text("عضویت‌های من", fontWeight = FontWeight.Bold, fontSize = 16.sp)
            Spacer(Modifier.height(8.dp))
            val ms = memberships
            if (ms.isNullOrEmpty()) Text("عضویتی یافت نشد")
            else LazyColumn {
                items(ms) { m ->
                    Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Column(Modifier.padding(12.dp)) {
                            Text(m.planTitle, fontWeight = FontWeight.Bold)
                            Text("${m.daysLeft} روز باقی‌مانده" +
                                (m.sessionsLeft?.let { " — $it جلسه" } ?: "") +
                                " — وضعیت: ${m.status}", fontSize = 12.sp)
                        }
                    }
                }
            }
        }
    }
}
