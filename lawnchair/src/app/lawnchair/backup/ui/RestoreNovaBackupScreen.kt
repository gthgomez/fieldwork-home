package app.lawnchair.backup.ui

import android.app.Activity
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import app.lawnchair.backup.NovaBackupConverter.NovaBackupInfo
import app.lawnchair.backup.NovaKind
import app.lawnchair.backup.NovaSkip
import app.lawnchair.backup.ui.RestoreNovaBackupViewModel.Event
import app.lawnchair.backup.ui.RestoreNovaBackupViewModel.State
import app.lawnchair.ui.preferences.LocalIsExpandedScreen
import app.lawnchair.ui.preferences.LocalNavController
import app.lawnchair.ui.preferences.components.layout.PreferenceGroup
import app.lawnchair.ui.preferences.components.layout.PreferenceLayoutLazyColumn
import app.lawnchair.ui.preferences.components.layout.PreferenceTemplate
import app.lawnchair.ui.preferences.navigation.RestoreNovaBackup
import app.lawnchair.util.BackHandler
import app.lawnchair.util.restartLauncher
import com.android.launcher3.R
import java.util.Base64
import kotlinx.coroutines.flow.Flow

fun NavGraphBuilder.restoreNovaBackupGraph() {
    composable<RestoreNovaBackup> { backStackEntry ->
        val route: RestoreNovaBackup = backStackEntry.toRoute()
        val backupUri = remember {
            String(Base64.getDecoder().decode(route.base64Uri)).toUri()
        }
        val viewModel: RestoreNovaBackupViewModel = viewModel()
        DisposableEffect(key1 = null) {
            viewModel.init(backupUri)
            onDispose { }
        }
        RestoreNovaBackupScreen()
    }
}

@Composable
internal fun RestoreNovaBackupScreen(
    viewModel: RestoreNovaBackupViewModel = viewModel(),
) {
    val state = viewModel.state.collectAsStateWithLifecycle()

    CollectEvents(viewModel.events)

    val current = state.value
    if (current is State.Success && current.isRestoring) BackHandler {}

    PreferenceLayoutLazyColumn(
        label = stringResource(id = R.string.restore_nova_backup),
        backArrowVisible = !LocalIsExpandedScreen.current,
    ) {
        when (current) {
            is State.Success -> novaReview(current, viewModel::restore)
            is State.Loading -> item { RestoreNovaBackupLoading() }
            is State.Error -> item { RestoreNovaBackupError(R.string.invalid_nova_backup_file) }
            is State.HomeUnavailable -> item { RestoreNovaBackupError(R.string.nova_home_unavailable) }
        }
    }
}

private fun LazyListScope.novaReview(state: State.Success, onRestore: () -> Unit) {
    val plan = state.info.plan
    val inset = Modifier.padding(horizontal = 24.dp, vertical = 8.dp)
    item {
        BackupInfoGroup(state.info)
        Text(
            stringResource(
                R.string.nova_import_summary,
                plan.placements.size,
                plan.grid.columns,
                plan.grid.rows,
                plan.skipped.size,
            ),
            modifier = inset,
        )
        if (state.info.locked) Text(stringResource(R.string.home_screen_locked), modifier = inset)
        if (plan.placements.isEmpty()) Text(stringResource(R.string.nova_import_empty), modifier = inset)
    }
    items(plan.placements, key = { it.source }) { row ->
        val title = row.target.title.ifEmpty { stringResource(R.string.nova_folder_label) }
        val text = if (row.folder != null) {
            stringResource(R.string.nova_import_child, row.source, title, row.folder, row.rank + 1)
        } else {
            stringResource(
                if (row.adjusted) R.string.nova_import_adjusted else R.string.nova_import_position,
                row.source,
                title,
                row.page - plan.grid.firstPage + 1,
                row.x + 1,
                row.y + 1,
            )
        }
        Text(text, modifier = inset)
    }
    items(plan.skipped.toList(), key = { it.first }) { (id, reason) ->
        val message = when (reason) {
            NovaSkip.PROFILE -> R.string.nova_skip_profile
            NovaSkip.GEOMETRY -> R.string.nova_skip_geometry
            NovaSkip.UNSUPPORTED -> R.string.nova_skip_unsupported
            NovaSkip.REBIND -> R.string.nova_skip_rebind
            NovaSkip.MISSING_WIDGET -> R.string.nova_skip_widget
            NovaSkip.UNRESOLVED -> R.string.nova_skip_unresolved
            NovaSkip.FOLDER -> R.string.nova_skip_folder
            NovaSkip.OVERFLOW -> R.string.nova_skip_overflow
        }
        Text(stringResource(R.string.nova_import_skipped, id, stringResource(message)), modifier = inset)
    }
    item {
        Button(
            onClick = onRestore,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            enabled = !state.isRestoring && !state.info.locked && plan.placements.isNotEmpty(),
        ) {
            Text(text = stringResource(id = R.string.nova_import_action))
        }
    }
}

@Composable
private fun BackupInfoGroup(info: NovaBackupInfo) {
    PreferenceGroup(heading = stringResource(R.string.nova_import_archive)) {
        if (info.columns != null && info.rows != null) {
            BackupInfoStringPreference(
                R.string.nova_grid_label,
                stringResource(R.string.nova_grid_value, info.columns, info.rows),
            )
        }
        BackupInfoIntPreference(R.string.nova_dock_label, info.hotseatCount)
        val placements = info.plan.placements
        BackupInfoIntPreference(R.string.nova_app_label, placements.count { it.kind == NovaKind.APP })
        BackupInfoIntPreference(R.string.nova_folder_label, placements.count { it.kind == NovaKind.FOLDER })
        BackupInfoIntPreference(R.string.nova_shortcut_label, placements.count { it.kind == NovaKind.SHORTCUT })
    }
}

@Composable
private fun BackupInfoIntPreference(@StringRes labelRes: Int, value: Int?) {
    if (value != null && value > 0) {
        PreferenceTemplate(
            title = { Text(text = stringResource(labelRes)) },
            description = { Text(text = value.toString()) },
        )
    }
}

@Composable
private fun BackupInfoStringPreference(@StringRes labelRes: Int, value: String?) {
    if (!value.isNullOrEmpty()) {
        PreferenceTemplate(
            title = { Text(text = stringResource(labelRes)) },
            description = { Text(text = value) },
        )
    }
}

@Composable
private fun RestoreNovaBackupLoading() {
    Box(modifier = Modifier.fillMaxSize()) {
        CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
    }
}

@Composable
private fun RestoreNovaBackupError(@StringRes message: Int) {
    val context = LocalContext.current
    val backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher

    LaunchedEffect(Unit) {
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        backDispatcher?.onBackPressed()
    }
}

@Composable
private fun CollectEvents(events: Flow<Event>) {
    val context = LocalContext.current

    LaunchedEffect(Unit) {
        events.collect { event ->
            when (event) {
                is Event.RestoreSuccess -> {
                    Toast.makeText(context, R.string.nova_import_success, Toast.LENGTH_SHORT)
                        .show()
                    restartLauncher(context)
                }

                is Event.RestoreError -> {
                    Toast.makeText(context, R.string.nova_import_failed, Toast.LENGTH_SHORT)
                        .show()
                }
            }
        }
    }
}

@Composable
fun restoreNovaBackupOpener(): () -> Unit {
    val navController = LocalNavController.current

    val request =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (it.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
            val uri = it.data?.data ?: return@rememberLauncherForActivityResult

            val base64Uri = Base64.getEncoder().encodeToString(uri.toString().toByteArray())
            navController.navigate(RestoreNovaBackup(base64Uri))
        }

    return {
        Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*")
            .let { request.launch(it) }
    }
}
