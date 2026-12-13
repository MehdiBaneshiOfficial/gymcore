package ir.gymecosystem.desktop

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import ir.gymecosystem.client.GymApiClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * GYM ECOSYSTEM desktop manager app.
 * Login via phone OTP, then a live manager dashboard (members, revenue).
 * All business data flows through GymApiClient — same API as Android.
 */
fun main() = application {
    Window(title = "GYM ECOSYSTEM — مدیریت باشگاه", onCloseRequest = ::exitApplication) {
        MaterialTheme {
            App()
        }
    }
}

@Composable
fun App() {
    var token by remember { mutableStateOf<String?>(null) }
    var gymId by remember { mutableStateOf<Long?>(null) }
    val api = remember { GymApiClient("http://127.0.0.1:8080") }
    val scope = rememberCoroutineScope()

    if (token == null) {
        LoginScreen(api) { tok, gid ->
            token = tok; gymId = gid
        }
    } else {
        ManagerShell(api, token!!, gymId, scope, onLogout = { token = null; gymId = null })
    }
}

@Composable
fun LoginScreen(api: GymApiClient, onLoggedIn: (String, Long?) -> Unit) {
    var phone by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var step by remember { mutableStateOf(1) } // 1=phone, 2=code
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colors.background) {
        Column(
            Modifier.fillMaxSize().padding(40.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text("باشگاه‌ها", fontSize = 28.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Text("ورود مدیر باشگاه", fontSize = 14.sp, color = Color.Gray)
            Spacer(Modifier.height(32.dp))
            if (step == 1) {
                OutlinedTextField(
                    value = phone, onValueChange = { phone = it },
                    label = { Text("شماره موبایل (09xxxxxxxxx)") },
                    modifier = Modifier.fillMaxWidth(0.4f))
                Spacer(Modifier.height(16.dp))
                Button(
                    onClick = {
                        busy = true; error = null
                        scope.launch {
                            val ok = withContext(Dispatchers.IO) { api.requestOtp(phone) }
                            busy = false
                            if (ok) step = 2 else error = "شماره نامعتبر است"
                        }
                    },
                    enabled = !busy && phone.isNotBlank()) { if (busy) CircularProgressIndicator(Modifier.size(18.dp)) else Text("دریافت کد") }
            } else {
                Text("کد تأیید ارسال شد (در حالت توسعه در لاگ سرور)", fontSize = 12.sp)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = code, onValueChange = { code = it },
                    label = { Text("کد ۶ رقمی") },
                    modifier = Modifier.fillMaxWidth(0.4f))
                Spacer(Modifier.height(16.dp))
                Button(
                    onClick = {
                        busy = true; error = null
                        scope.launch {
                            val login = withContext(Dispatchers.IO) { api.verifyOtp(phone, code) }
                            busy = false
                            if (login != null) {
                                // find the manager's gym from the public list of their staff scope:
                                // dashboard needs a gymId; the JWT carries it, but the client
                                // derives it lazily — first gym in the catalog the token can read.
                                onLoggedIn(login.token, null)
                            } else error = "کد اشتباه یا منقضی است"
                        }
                    },
                    enabled = !busy && code.isNotBlank()) { if (busy) CircularProgressIndicator(Modifier.size(18.dp)) else Text("ورود") }
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = { step = 1 }) { Text("بازگشت") }
            }
            error?.let {
                Spacer(Modifier.height(12.dp))
                Text(it, color = MaterialTheme.colors.error, fontSize = 13.sp)
            }
        }
    }
}

@OptIn(ExperimentalMaterialApi::class)
@Composable
fun ManagerShell(api: GymApiClient, token: String, gymId: Long?, scope: kotlinx.coroutines.CoroutineScope, onLogout: () -> Unit) {
    api.setToken(token)
    var overview by remember { mutableStateOf<GymApiClient.DashboardOverview?>(null) }
    var gyms by remember { mutableStateOf(listOf<GymApiClient.GymSummary>()) }
    var selectedGym by remember { mutableStateOf<Long?>(gymId) }
    var error by remember { mutableStateOf<String?>(null) }
    var loadedFor by remember { mutableStateOf<Long?>(null) }

    LaunchedEffect(Unit) {
        gyms = withContext(Dispatchers.IO) { api.gyms() }
        if (selectedGym == null && gyms.isNotEmpty()) selectedGym = gyms[0].id
    }
    LaunchedEffect(selectedGym) {
        val g = selectedGym ?: return@LaunchedEffect
        try {
            overview = withContext(Dispatchers.IO) { api.dashboard(g) }
            loadedFor = g
            error = null
        } catch (e: Exception) { error = e.message }
    }

    Scaffold(
        topBar = {
            TopAppBar(title = { Text("پنل مدیر باشگاه") },
                actions = { TextButton(onClick = onLogout) { Text("خروج") } })
        }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(24.dp)) {
            // gym selector
            if (gyms.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("باشگاه: ", fontWeight = FontWeight.Bold)
                    Spacer(Modifier.width(8.dp))
                    gyms.forEach { g ->
                        Button(
                            onClick = { selectedGym = g.id },
                            colors = if (selectedGym == g.id) ButtonDefaults.buttonColors()
                                     else ButtonDefaults.outlinedButtonColors()) {
                            Text(g.name)
                        }
                        Spacer(Modifier.width(6.dp))
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
            val d = overview
            if (d != null && loadedFor == selectedGym) {
                LazyColumn {
                    item {
                        Row {
                            StatCard("کل اعضا", d.totalMembers.toString())
                            StatCard("عضویت فعال", d.activeMemberships.toString())
                            StatCard("ورودی امروز", d.todayCheckins.toString())
                            StatCard("داخل باشگاه", d.membersCurrentlyInside.toString())
                        }
                    }
                    item {
                        Spacer(Modifier.height(16.dp))
                        Row {
                            StatCard("درآمد شهریه (تومان)", d.lifetimeTuitionToman.toString())
                            StatCard("کارمزد پلتفرم (تومان)", d.lifetimePlatformFeeToman.toString())
                            StatCard("مجموع (تومان)", d.lifetimeTotalToman.toString())
                        }
                    }
                }
            } else {
                error?.let { Text("خطا در دریافت اطلاعات: $it", color = MaterialTheme.colors.error) }
                    ?: CircularProgressIndicator()
            }
        }
    }
}

@Composable
fun RowScope.StatCard(label: String, value: String) {
    Card(Modifier.weight(1f).padding(6.dp), elevation = 4.dp) {
        Column(Modifier.padding(14.dp)) {
            Text(label, fontSize = 12.sp, color = Color.Gray)
            Spacer(Modifier.height(4.dp))
            Text(value, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        }
    }
}
