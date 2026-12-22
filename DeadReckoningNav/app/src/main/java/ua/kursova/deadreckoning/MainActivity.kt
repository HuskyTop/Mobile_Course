package ua.kursova.deadreckoning

import android.Manifest
import android.app.Activity
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import ua.kursova.deadreckoning.ui.DriveScreen
import ua.kursova.deadreckoning.ui.HomeScreen
import ua.kursova.deadreckoning.ui.NavViewModel
import ua.kursova.deadreckoning.ui.Screen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = Color(0xFF007AFF))) { NavApp() }
        }
    }
}

@Composable
private fun NavApp(vm: NavViewModel = viewModel()) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    var after by remember { mutableStateOf(0) } // 1 — їзда без маршруту, 2 — «Їхати»
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        vm.onPermission(ok)
        if (ok) { if (after == 1) vm.startDrive() else if (after == 2) vm.go() }
        after = 0
    }
    fun granted() = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    fun withLocation(kind: Int, action: () -> Unit) {
        if (granted()) action() else { after = kind; launcher.launch(Manifest.permission.ACCESS_FINE_LOCATION) }
    }
    // при запуску одразу просимо геолокацію, щоб показати «моє місце» на мапі
    LaunchedEffect(Unit) {
        if (granted()) vm.onPermission(true) else launcher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
    }
    BackHandler(enabled = ui.screen != Screen.HOME || ui.plan != null) {
        if (ui.screen != Screen.HOME) vm.openHome() else vm.cancelPlan()
    }
    when (ui.screen) {
        Screen.HOME -> HomeScreen(
            ui = ui, onSearch = vm::search, onPick = vm::pick, onMapTap = vm::mapTap, onMapLong = vm::mapLongPress,
            onRecenter = vm::recenter, onBuild = vm::buildRoute, onChangeStart = vm::beginPickStart, onStartMyLoc = vm::startFromMyLocation,
            onCancelPlan = vm::cancelPlan, onGo = { withLocation(2) { vm.go() } }, onSimulatePlan = vm::simulatePlan,
            onDemo = vm::startDemo, onFreeDrive = { withLocation(1) { vm.startDrive() } },
            onCancelBusy = vm::cancelBusy, onDismissHint = vm::dismissHint
        )
        else -> DriveScreen(vm)
    }
}
