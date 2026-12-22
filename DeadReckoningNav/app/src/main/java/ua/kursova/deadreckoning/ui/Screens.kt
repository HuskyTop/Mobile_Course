package ua.kursova.deadreckoning.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.ui.text.input.ImeAction
import ua.kursova.deadreckoning.data.Place
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import ua.kursova.deadreckoning.domain.geo.LatLon
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ua.kursova.deadreckoning.domain.nav.NavMode
import kotlin.math.roundToInt

private val Blue = Color(0xFF007AFF)
private val Orange = Color(0xFFE08600)
private val Green = Color(0xFF1E9E4A)
private val Red = Color(0xFFD32F2F)
private val Panel = Color(0xFF1C1C1E)
private val PanelButton = Color(0xFF3A3A3C)

// ------------------------------------------------------------------ головний екран: мапа + пошук (як у картах)

@Composable
fun HomeScreen(
    ui: UiState,
    onSearch: (String) -> Unit,
    onPick: (Place) -> Unit,
    onMapTap: (LatLon) -> Unit,
    onMapLong: (LatLon) -> Unit,
    onRecenter: () -> Unit,
    onBuild: () -> Unit,
    onChangeStart: () -> Unit,
    onStartMyLoc: () -> Unit,
    onCancelPlan: () -> Unit,
    onGo: () -> Unit,
    onSimulatePlan: () -> Unit,
    onDemo: () -> Unit,
    onFreeDrive: () -> Unit,
    onCancelBusy: () -> Unit,
    onDismissHint: () -> Unit
) {
    var query by rememberSaveable { mutableStateOf("") }
    val plan = ui.plan
    Box(Modifier.fillMaxSize()) {
        PlanMap(ui.myLoc, plan, ui.recenter, onMapTap, onMapLong, Modifier.fillMaxSize())

        // верхня плашка: пошук
        Column(Modifier.fillMaxWidth().statusBarsPadding().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Card(shape = RoundedCornerShape(28.dp), colors = CardDefaults.cardColors(containerColor = Color.White), elevation = CardDefaults.cardElevation(6.dp)) {
                Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextField(
                        value = query, onValueChange = { query = it }, singleLine = true, modifier = Modifier.weight(1f),
                        placeholder = { Text("Пошук місця") },
                        colors = TextFieldDefaults.colors(focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent, focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { onSearch(query) })
                    )
                    TextButton({ onSearch(query) }, enabled = query.trim().length >= 2 && !ui.search.loading) { Text(if (ui.search.loading) "…" else "Знайти") }
                }
            }
            if (ui.search.results.isNotEmpty() || ui.search.message != null) {
                Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = Color.White), elevation = CardDefaults.cardElevation(6.dp)) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                        ui.search.message?.let { Text(it, Modifier.padding(vertical = 10.dp), fontSize = 13.sp, color = Orange) }
                        ui.search.results.forEach { p ->
                            Column(Modifier.fillMaxWidth().clickable { query = p.title; onPick(p) }.padding(vertical = 10.dp)) {
                                Text(p.title, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                                if (p.subtitle.isNotBlank()) Text(p.subtitle, fontSize = 12.sp, color = Color.Gray, maxLines = 2)
                            }
                            Divider()
                        }
                    }
                }
            }
            if (plan == null) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChipBtn("▶ Симуляція поїздки", onClick = onDemo)
                    ChipBtn("Їзда без маршруту", onClick = onFreeDrive)
                }
            }
            if (plan?.pickingStart == true) {
                Card(colors = CardDefaults.cardColors(containerColor = Green)) {
                    Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Торкніться мапи, щоб поставити старт", Modifier.weight(1f), color = Color.White, fontSize = 14.sp)
                        TextButton(onStartMyLoc) { Text("Моє місце", color = Color.White) }
                    }
                }
            }
            ui.hint?.let {
                Card(colors = CardDefaults.cardColors(containerColor = Color(0xFFFFEBEE))) {
                    Column(Modifier.padding(12.dp)) {
                        Text(it, fontSize = 13.sp, color = Red)
                        TextButton(onDismissHint, Modifier.align(Alignment.End)) { Text("Закрити") }
                    }
                }
            }
        }

        // кнопка «моє місце»
        if (plan?.route == null) {
            FloatingActionButton(
                onClick = onRecenter, containerColor = Color.White,
                modifier = Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(end = 16.dp, bottom = if (plan == null) 24.dp else 190.dp)
            ) { Text("◎", fontSize = 24.sp, color = Blue) }
        }

        // нижня панель плану
        if (plan != null) {
            Card(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
                shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                colors = CardDefaults.cardColors(containerColor = Color.White), elevation = CardDefaults.cardElevation(10.dp)
            ) {
                Column(Modifier.navigationBarsPadding().padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(plan.dest.title, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    if (plan.dest.subtitle.isNotBlank()) Text(plan.dest.subtitle, fontSize = 13.sp, color = Color.Gray, maxLines = 2)
                    if (plan.route == null) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(if (plan.start == null) "Старт: моє місце" else "Старт: точка на мапі", Modifier.weight(1f), fontSize = 14.sp)
                            TextButton(onChangeStart) { Text("Змінити старт") }
                        }
                        Button(onBuild, Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(26.dp)) { Text("Прокласти маршрут", fontSize = 17.sp) }
                    } else {
                        val minutes = (plan.lengthM / 1000.0 / 35.0 * 60.0).roundToInt().coerceAtLeast(1)
                        Text("${fmtDist(plan.lengthM)} · ≈ $minutes хв", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Blue)
                        plan.warning?.let { Text(it, fontSize = 12.sp, color = Orange) }
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(onGo, Modifier.weight(1f).height(52.dp), shape = RoundedCornerShape(26.dp)) { Text("Їхати", fontSize = 16.sp) }
                            Button(onSimulatePlan, Modifier.weight(1f).height(52.dp), shape = RoundedCornerShape(26.dp), colors = ButtonDefaults.buttonColors(containerColor = Green)) { Text("Симуляція", fontSize = 16.sp) }
                        }
                    }
                    TextButton(onCancelPlan, Modifier.align(Alignment.CenterHorizontally)) { Text(if (plan.route == null) "Скасувати" else "Закрити маршрут") }
                }
            }
        }

        ui.busy?.let {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)).clickable(enabled = false) {}, contentAlignment = Alignment.Center) {
                Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
                    Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        CircularProgressIndicator()
                        Text(it, fontSize = 15.sp)
                        TextButton(onCancelBusy) { Text("Скасувати") }
                    }
                }
            }
        }
    }
}

// ------------------------------------------------------------------ екран водія / демо (портрет, кнопки по боках)

@Composable
fun DriveScreen(vm: NavViewModel) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val demo = ui.demo
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        NavMap(ui.nav, ui.headingUp, demo, ui.trip?.route?.points, Modifier.fillMaxSize())
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Hud(ui, Modifier.weight(1f))
            if (demo != null) DemoHud(demo, Modifier.weight(1f))
        }
        SidePanel("ШВИДКІСТЬ", "+5", "−5", { vm.speed(5.0) }, { vm.speed(-5.0) }, Modifier.align(Alignment.CenterStart))
        SidePanel("МІСЦЕ", "+10 м", "−10 м", { vm.nudge(10.0) }, { vm.nudge(-10.0) }, Modifier.align(Alignment.CenterEnd))
        BottomBar(ui, vm, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(8.dp))
        ui.hint?.let { HintBanner(it, vm::dismissHint, Modifier.align(Alignment.Center)) }
        if (ui.trip?.arrived == true) ArrivedCard(ui.trip!!.destName, vm, Modifier.align(Alignment.Center))
        if (demo?.finished == true) FinishCard(demo, vm, Modifier.align(Alignment.Center))
    }
}

@Composable
private fun SidePanel(title: String, plus: String, minus: String, onPlus: () -> Unit, onMinus: () -> Unit, modifier: Modifier) {
    Column(
        modifier.width(78.dp).padding(horizontal = 6.dp).background(Panel.copy(alpha = 0.78f), RoundedCornerShape(20.dp)).padding(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp), horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(title, color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        Button(onPlus, Modifier.fillMaxWidth().height(96.dp), contentPadding = PaddingValues(0.dp), colors = ButtonDefaults.buttonColors(containerColor = Blue), shape = RoundedCornerShape(16.dp)) {
            Text(plus, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        }
        Button(onMinus, Modifier.fillMaxWidth().height(96.dp), contentPadding = PaddingValues(0.dp), colors = ButtonDefaults.buttonColors(containerColor = PanelButton), shape = RoundedCornerShape(16.dp)) {
            Text(minus, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun Hud(ui: UiState, modifier: Modifier) {
    Card(modifier, colors = CardDefaults.cardColors(containerColor = Color.White.copy(alpha = 0.94f))) {
        val nav = ui.nav
        if (nav == null) {
            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(10.dp))
                Text(ui.busy ?: if (ui.screen == Screen.DEMO) "Готуємо симуляцію…" else "Очікування першого GPS-сигналу…", fontSize = 13.sp)
            }
            return@Card
        }
        val gps = nav.mode == NavMode.GPS
        Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text("${nav.speedKmh.roundToInt()}", fontSize = 38.sp, fontWeight = FontWeight.Bold, lineHeight = 48.sp)
                Text(" км/год", Modifier.padding(bottom = 8.dp), fontSize = 13.sp)
            }
            Text(
                if (gps) "GPS · ±${nav.uncertaintyM.roundToInt()} м" else "ІНЕРЦІАЛЬНО · ${nav.secondsWithoutGps.roundToInt()} с · ±${nav.uncertaintyM.roundToInt()} м",
                color = if (gps) Blue else Orange, fontWeight = FontWeight.Bold, fontSize = 13.sp
            )
            Text(
                when {
                    nav.onRoad -> nav.roadName ?: "Дорога без назви"
                    ui.roads == RoadsStatus.READY -> "Поза дорогами"
                    ui.roads == RoadsStatus.LOADING -> "Завантаження доріг…"
                    ui.roads == RoadsStatus.ERROR -> "Дороги недоступні"
                    else -> "Очікування доріг"
                },
                fontSize = 12.sp, maxLines = 1
            )
            ui.trip?.let { t ->
                Text("До мети: ${fmtDist(t.remainingM)}", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Blue)
                Text(t.destName, fontSize = 11.sp, maxLines = 1)
            }
            if (!nav.calibrated && ui.screen == Screen.DRIVE) Text("Калібрування: розженіться з GPS", fontSize = 11.sp, color = Orange)
            if (!ui.imuAvailable) Text("Немає потрібних датчиків руху", fontSize = 11.sp, color = Red)
        }
    }
}

@Composable
private fun DemoHud(d: DemoUi, modifier: Modifier) {
    Card(modifier, colors = CardDefaults.cardColors(containerColor = Color.White.copy(alpha = 0.94f))) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            val col = when { d.errorM < 15 -> Green; d.errorM < 40 -> Orange; else -> Red }
            Row(verticalAlignment = Alignment.Bottom) {
                Text("Δ ${d.errorM.roundToInt()} м", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = col)
                Text("  макс ${d.maxErrorM.roundToInt()}", fontSize = 12.sp)
            }
            if (d.noGps) Text("GPS немає", color = Red, fontWeight = FontWeight.Bold, fontSize = 13.sp)
            else Text("GPS є", color = Green, fontWeight = FontWeight.Bold, fontSize = 13.sp)
            LinearProgressIndicator(progress = { d.progress.toFloat().coerceIn(0f, 1f) }, Modifier.fillMaxWidth())
            Text("● справжнє ➤ оцінка", fontSize = 10.sp)
        }
    }
}

@Composable
fun ChipBtn(text: String, selected: Boolean = false, onClick: () -> Unit) {
    val mod = Modifier.height(40.dp)
    val pad = PaddingValues(horizontal = 14.dp)
    if (selected) Button(onClick, mod, contentPadding = pad) { Text(text, fontSize = 13.sp) }
    else FilledTonalButton(onClick, mod, contentPadding = pad, colors = ButtonDefaults.filledTonalButtonColors(containerColor = Color.White.copy(alpha = 0.94f))) { Text(text, fontSize = 13.sp) }
}

@Composable
private fun BottomBar(ui: UiState, vm: NavViewModel, modifier: Modifier) {
    Row(modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        ChipBtn("☰ Меню", onClick = vm::openHome)
        val demo = ui.demo
        if (demo != null) {
            ChipBtn(if (demo.playing) "⏸ Пауза" else "▶ Грати", onClick = vm::demoTogglePlay)
            for (m in intArrayOf(1, 2, 4, 8, 16)) ChipBtn("×$m", demo.multiplier == m) { vm.demoSpeed(m) }
            ChipBtn("↻ Заново", onClick = vm::demoRestart)
        } else {
            ChipBtn("До дороги", onClick = vm::snap)
        }
        ChipBtn(if (ui.jammed) "GPS вимкнено" else "Глушити GPS", ui.jammed) { vm.setJammed(!ui.jammed) }
        ChipBtn(if (ui.headingUp) "Мапа за курсом" else "Північ угорі", ui.headingUp) { vm.setHeadingUp(!ui.headingUp) }
    }
}

@Composable
private fun HintBanner(text: String, onDismiss: () -> Unit, modifier: Modifier) {
    Card(modifier.padding(16.dp).widthIn(max = 380.dp), colors = CardDefaults.cardColors(containerColor = Color.White)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(text, fontSize = 14.sp, color = Red)
            TextButton(onDismiss, Modifier.align(Alignment.End)) { Text("Закрити") }
        }
    }
}

@Composable
private fun FinishCard(d: DemoUi, vm: NavViewModel, modifier: Modifier) {
    Card(modifier.widthIn(max = 380.dp), colors = CardDefaults.cardColors(containerColor = Color.White)) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Фініш", fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Text("Маршрут: ${(d.route.lengthM).roundToInt()} м, із них без GPS: ${d.route.tunnelM.roundToInt()} м", fontSize = 14.sp)
            Text("Похибка, коли GPS повернувся: ${d.exitErrorM?.roundToInt() ?: "—"} м", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Text("Середня без GPS: ${d.meanErrorM.roundToInt()} м · максимальна: ${d.maxErrorM.roundToInt()} м", fontSize = 14.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                Button(vm::demoRestart) { Text("Ще раз") }
                OutlinedButton(vm::openHome) { Text("Меню") }
            }
        }
    }
}

private fun fmtDist(m: Double) = if (m >= 1000) "%.1f км".format(java.util.Locale.US, m / 1000) else "${(m / 10).roundToInt() * 10} м"

@Composable
private fun ArrivedCard(dest: String, vm: NavViewModel, modifier: Modifier) {
    Card(modifier.widthIn(max = 380.dp), colors = CardDefaults.cardColors(containerColor = Color.White)) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Ви прибули", fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Text(dest, fontSize = 14.sp)
            Button(vm::openHome) { Text("Меню") }
        }
    }
}
