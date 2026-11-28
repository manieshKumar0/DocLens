package com.example

import android.app.Application
import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.FolderCopy
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.FolderCopy
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.cloud.attemptAutoSignIn
import com.example.cloud.authStateFlow
import com.example.cloud.configureAppCheck
import com.example.data.local.AppDatabase
import com.example.data.local.SettingsPreferences
import com.example.data.repository.DocumentRepository
import com.example.ui.screens.CloudDriveScreen
import com.example.ui.screens.DocumentDetailScreen
import com.example.ui.screens.LibraryScreen
import com.example.ui.screens.OcrLabScreen
import com.example.ui.screens.ScannerScreen
import com.example.ui.theme.DocLensTheme
import com.example.viewmodel.MainViewModel
import com.google.firebase.Firebase
import com.google.firebase.auth.auth

private object Routes {
    const val LIBRARY = "library"
    const val SCANNER = "scanner"
    const val OCR_LAB = "ocr_lab"
    const val CLOUD_DRIVE = "cloud_drive"
    const val DETAIL = "detail/{docId}"

    fun detail(docId: String) = "detail/$docId"
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // STEP 1: Configure App Check with launch intent before any UI, ViewModel, or Firebase call
        configureAppCheck(this, intent)

        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(
                AndroidColor.TRANSPARENT,
                AndroidColor.TRANSPARENT
            ),
            navigationBarStyle = SystemBarStyle.light(
                AndroidColor.TRANSPARENT,
                AndroidColor.TRANSPARENT
            )
        )

        setContent {
            DocLensAppRoot()
        }
    }
}

@Composable
fun DocLensAppRoot() {
    val context = LocalContext.current
    val mainViewModel: MainViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                val app = checkNotNull(this[APPLICATION_KEY])
                val db = AppDatabase.getInstance(app)
                val repo = DocumentRepository(app, db.documentDao())
                val prefs = SettingsPreferences(app)
                MainViewModel(repo, prefs)
            }
        }
    )

    val prefs by mainViewModel.userPreferences.collectAsStateWithLifecycle()
    val statusBanner by mainViewModel.statusBanner.collectAsStateWithLifecycle()
    val currentUser by Firebase.auth.authStateFlow().collectAsStateWithLifecycle(
        initialValue = Firebase.auth.currentUser
    )

    // Silent background Credential Manager sign-in if previously authorized (never blocks offline mode)
    LaunchedEffect(Unit) {
        val cm = CredentialManager.create(context)
        attemptAutoSignIn(
            context = context,
            credentialManager = cm,
            onAuthSuccess = {},
            onUnauthenticated = {},
            scope = this
        )
    }

    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(statusBanner) {
        val msg = statusBanner
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            mainViewModel.clearStatusBanner()
        }
    }

    val activity = context as? ComponentActivity
    LaunchedEffect(prefs.darkMode) {
        activity?.enableEdgeToEdge(
            statusBarStyle = if (prefs.darkMode) {
                SystemBarStyle.dark(AndroidColor.TRANSPARENT)
            } else {
                SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
            },
            navigationBarStyle = if (prefs.darkMode) {
                SystemBarStyle.dark(AndroidColor.TRANSPARENT)
            } else {
                SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
            }
        )
    }

    DocLensTheme(darkTheme = prefs.darkMode) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background
        ) {
            val navController = rememberNavController()
            val navBackStack by navController.currentBackStackEntryAsState()
            val currentRoute = navBackStack?.destination?.route
            val showChrome = currentRoute in setOf(Routes.LIBRARY, Routes.OCR_LAB, Routes.CLOUD_DRIVE)

            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val isWideScreen = maxWidth >= 600.dp

                Scaffold(
                    contentWindowInsets = WindowInsets.safeDrawing,
                    snackbarHost = { SnackbarHost(snackbarHostState) },
                    bottomBar = {
                        if (showChrome && !isWideScreen) {
                            NavigationBar(
                                containerColor = MaterialTheme.colorScheme.surface
                            ) {
                                NavigationBarItem(
                                    selected = currentRoute == Routes.LIBRARY,
                                    onClick = {
                                        navController.navigate(Routes.LIBRARY) {
                                            popUpTo(Routes.LIBRARY) { inclusive = false }
                                            launchSingleTop = true
                                        }
                                    },
                                    icon = {
                                        Icon(
                                            if (currentRoute == Routes.LIBRARY) Icons.Rounded.FolderCopy else Icons.Outlined.FolderCopy,
                                            contentDescription = "Library"
                                        )
                                    },
                                    label = { Text("Library") },
                                    modifier = Modifier.testTag("nav_library")
                                )
                                NavigationBarItem(
                                    selected = currentRoute == Routes.OCR_LAB,
                                    onClick = {
                                        navController.navigate(Routes.OCR_LAB) {
                                            popUpTo(Routes.LIBRARY) { inclusive = false }
                                            launchSingleTop = true
                                        }
                                    },
                                    icon = {
                                        Icon(
                                            if (currentRoute == Routes.OCR_LAB) Icons.Rounded.AutoAwesome else Icons.Outlined.AutoAwesome,
                                            contentDescription = "OCR Lab"
                                        )
                                    },
                                    label = { Text("OCR Lab") },
                                    modifier = Modifier.testTag("nav_ocr_lab")
                                )
                                NavigationBarItem(
                                    selected = currentRoute == Routes.CLOUD_DRIVE,
                                    onClick = {
                                        navController.navigate(Routes.CLOUD_DRIVE) {
                                            popUpTo(Routes.LIBRARY) { inclusive = false }
                                            launchSingleTop = true
                                        }
                                    },
                                    icon = {
                                        Icon(
                                            if (currentRoute == Routes.CLOUD_DRIVE) Icons.Rounded.Settings else Icons.Outlined.Settings,
                                            contentDescription = "Settings"
                                        )
                                    },
                                    label = { Text("Settings") },
                                    modifier = Modifier.testTag("nav_settings")
                                )
                            }
                        }
                    }
                ) { innerPadding ->
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                    ) {
                        if (showChrome && isWideScreen) {
                            NavigationRail(
                                containerColor = MaterialTheme.colorScheme.surface
                            ) {
                                Spacer(modifier = Modifier.weight(1f))
                                NavigationRailItem(
                                    selected = currentRoute == Routes.LIBRARY,
                                    onClick = { navController.navigate(Routes.LIBRARY) { launchSingleTop = true } },
                                    icon = { Icon(Icons.Rounded.FolderCopy, contentDescription = "Library") },
                                    label = { Text("Library") }
                                )
                                NavigationRailItem(
                                    selected = currentRoute == Routes.OCR_LAB,
                                    onClick = { navController.navigate(Routes.OCR_LAB) { launchSingleTop = true } },
                                    icon = { Icon(Icons.Rounded.AutoAwesome, contentDescription = "OCR Lab") },
                                    label = { Text("OCR Lab") }
                                )
                                NavigationRailItem(
                                    selected = currentRoute == Routes.CLOUD_DRIVE,
                                    onClick = { navController.navigate(Routes.CLOUD_DRIVE) { launchSingleTop = true } },
                                    icon = { Icon(Icons.Rounded.Settings, contentDescription = "Settings") },
                                    label = { Text("Settings") }
                                )
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }

                        Box(modifier = Modifier.weight(1f)) {
                            NavHost(
                                navController = navController,
                                startDestination = Routes.LIBRARY
                            ) {
                                composable(Routes.LIBRARY) {
                                    LibraryScreen(
                                        viewModel = mainViewModel,
                                        onNavigateToScanner = { navController.navigate(Routes.SCANNER) },
                                        onNavigateToOcrLab = { navController.navigate(Routes.OCR_LAB) },
                                        onOpenDocument = { id -> navController.navigate(Routes.detail(id)) }
                                    )
                                }
                                composable(Routes.SCANNER) {
                                    ScannerScreen(
                                        viewModel = mainViewModel,
                                        onBack = { navController.popBackStack() },
                                        onSavedDocument = { savedId ->
                                            navController.navigate(Routes.detail(savedId)) {
                                                popUpTo(Routes.SCANNER) { inclusive = true }
                                            }
                                        }
                                    )
                                }
                                composable(Routes.OCR_LAB) {
                                    OcrLabScreen(viewModel = mainViewModel)
                                }
                                composable(Routes.CLOUD_DRIVE) {
                                    CloudDriveScreen(
                                        mainViewModel = mainViewModel,
                                        currentUser = currentUser,
                                        onOpenDocument = { id -> navController.navigate(Routes.detail(id)) }
                                    )
                                }
                                composable(
                                    route = Routes.DETAIL,
                                    arguments = listOf(navArgument("docId") { type = NavType.StringType })
                                ) { backStackEntry ->
                                    val docId = backStackEntry.arguments?.getString("docId").orEmpty()
                                    DocumentDetailScreen(
                                        documentId = docId,
                                        viewModel = mainViewModel,
                                        onBack = { navController.popBackStack() }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
