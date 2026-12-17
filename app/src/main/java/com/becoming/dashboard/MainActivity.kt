package com.becoming.dashboard

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.becoming.dashboard.ui.PersonalDashboardApp
import com.becoming.dashboard.ui.PlannerViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    companion object {
        const val RETURN_TO_FOCUS = "com.becoming.dashboard.RETURN_TO_FOCUS"
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == RETURN_TO_FOCUS) viewModel.selectTab(com.becoming.dashboard.ui.MainTab.FOCUS)
    }

    private val viewModel: PlannerViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.action == RETURN_TO_FOCUS) viewModel.selectTab(com.becoming.dashboard.ui.MainTab.FOCUS)

        setContent {
            val scope = rememberCoroutineScope()
            var pickedUri by remember { mutableStateOf<String?>(null) }
            var pickedLabel by remember { mutableStateOf<String?>(null) }

            val resourcePicker = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.OpenDocument()
            ) { uri: Uri? ->
                if (uri != null) {
                    runCatching {
                        contentResolver.takePersistableUriPermission(
                            uri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION
                        )
                    }
                    pickedUri = uri.toString()
                    pickedLabel = uri.lastPathSegment?.takeLast(24) ?: "Attached file"
                }
            }

            val exportLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.CreateDocument("application/json")
            ) { uri: Uri? ->
                if (uri != null) {
                    scope.launch(Dispatchers.IO) {
                        val json = viewModel.buildExportJson()
                        runCatching {
                            contentResolver.openOutputStream(uri)?.use { out ->
                                out.write(json.toByteArray(Charsets.UTF_8))
                            }
                        }
                    }
                }
            }

            val importLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.OpenDocument()
            ) { uri: Uri? ->
                if (uri != null) {
                    scope.launch(Dispatchers.IO) {
                        val raw = runCatching {
                            contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                        }.getOrNull()
                        if (!raw.isNullOrBlank()) {
                            withContext(Dispatchers.Main) {
                                viewModel.importBackupJson(raw)
                            }
                        }
                    }
                }
            }

            PersonalDashboardApp(
                viewModel = viewModel,
                onPickResourceFile = {
                    resourcePicker.launch(arrayOf("application/pdf", "video/*", "*/*"))
                },
                pickedResourceUri = pickedUri,
                pickedResourceLabel = pickedLabel,
                onClearPickedResource = {
                    pickedUri = null
                    pickedLabel = null
                },
                onExportBackup = {
                    exportLauncher.launch("becoming-personal-backup.json")
                },
                onImportBackup = {
                    importLauncher.launch(arrayOf("application/json", "text/*", "*/*"))
                }
            )
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.onAppResumed()
    }
}
