package org.libredrive.app.ui.navigation

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.PieChart
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import kotlinx.coroutines.launch
import org.libredrive.app.AppContainer
import org.libredrive.app.R
import org.libredrive.app.ui.config.ConfigScreen
import org.libredrive.app.ui.config.ConfigViewModel
import org.libredrive.app.ui.files.FilesScreen
import org.libredrive.app.ui.files.FilesViewModel
import org.libredrive.app.ui.status.StatusScreen
import org.libredrive.app.ui.status.StatusViewModel
import org.libredrive.app.ui.storage.StorageScreen
import org.libredrive.app.ui.storage.StorageViewModel

sealed class NavRoute(
    val route: String,
    val labelRes: Int,
    val icon: ImageVector,
) {
    data object Files : NavRoute("files", R.string.nav_files, Icons.Filled.Folder)
    data object Storage : NavRoute("storage", R.string.nav_storage, Icons.Filled.PieChart)
    data object Status : NavRoute("status", R.string.nav_status, Icons.Filled.Analytics)
    data object Config : NavRoute("config", R.string.nav_config, Icons.Filled.Settings)

    companion object {
        val destinations = listOf(Files, Storage, Status, Config)
    }
}

@Composable
fun LibreDriveApp(container: AppContainer) {
    val navController = rememberNavController()
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()
    val context = LocalContext.current

    val showMessage: (String) -> Unit = remember {
        { message ->
            coroutineScope.launch {
                snackbarHostState.showSnackbar(message)
            }
        }
    }

    val openBrowserUrl: (String) -> Unit = remember(context) {
        { url -> openUrlWithCustomTabs(context, url, showMessage) }
    }

    val factory = remember(container) {
        object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = when {
                modelClass.isAssignableFrom(FilesViewModel::class.java) -> FilesViewModel(container) as T
                modelClass.isAssignableFrom(StorageViewModel::class.java) -> StorageViewModel(container) as T
                modelClass.isAssignableFrom(StatusViewModel::class.java) -> StatusViewModel(container) as T
                modelClass.isAssignableFrom(ConfigViewModel::class.java) -> ConfigViewModel(container) as T
                else -> throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
            }
        }
    }

    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route

    val navigateTo: (String) -> Unit = { route ->
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            NavigationBar {
                NavRoute.destinations.forEach { dest ->
                    NavigationBarItem(
                        selected = currentRoute == dest.route,
                        onClick = { navigateTo(dest.route) },
                        icon = { Icon(dest.icon, contentDescription = stringResource(dest.labelRes)) },
                        label = { Text(stringResource(dest.labelRes)) },
                    )
                }
            }
        },
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = NavRoute.Files.route,
            modifier = Modifier.padding(innerPadding),
        ) {
            composable(NavRoute.Files.route) {
                val vm: FilesViewModel = viewModel(factory = factory)
                FilesScreen(
                    viewModel = vm,
                    onOpenSetup = { navigateTo(NavRoute.Config.route) },
                    onOpenStatus = { navigateTo(NavRoute.Status.route) },
                    onShowMessage = showMessage,
                )
            }
            composable(NavRoute.Storage.route) {
                val vm: StorageViewModel = viewModel(factory = factory)
                StorageScreen(
                    viewModel = vm,
                    onOpenSetup = { navigateTo(NavRoute.Config.route) },
                    onShowMessage = showMessage,
                )
            }
            composable(NavRoute.Status.route) {
                val vm: StatusViewModel = viewModel(factory = factory)
                StatusScreen(
                    viewModel = vm,
                    onShowMessage = showMessage,
                )
            }
            composable(NavRoute.Config.route) {
                val vm: ConfigViewModel = viewModel(factory = factory)
                ConfigScreen(
                    viewModel = vm,
                    openBrowserUrl = openBrowserUrl,
                    onShowMessage = showMessage,
                )
            }
        }
    }
}

private fun openUrlWithCustomTabs(
    context: Context,
    url: String,
    onError: (String) -> Unit,
) {
    val uri = Uri.parse(url)
    try {
        val customTabsIntent = CustomTabsIntent.Builder()
            .setShowTitle(true)
            .build()
        customTabsIntent.launchUrl(context, uri)
    } catch (_: Exception) {
        try {
            val viewIntent = Intent(Intent.ACTION_VIEW, uri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(viewIntent)
        } catch (e: Exception) {
            onError("No browser found to open link: ${e.message}")
        }
    }
}
