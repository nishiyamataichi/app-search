package com.example.appsearch

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class SearchActivity : ComponentActivity() {

    private var isLaunchingApp = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)

        val repository = AppRepository.get(this)
        setContent {
            MaterialTheme(colorScheme = lightColorScheme()) {
                SearchScreen(
                    repository = repository,
                    onDismiss = { finish() },
                    onLaunchApp = { app -> launchApp(app, repository) },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        isLaunchingApp = false
    }

    private fun launchApp(app: LaunchableApp, repository: AppRepository) {
        if (isLaunchingApp) {
            return
        }
        isLaunchingApp = true

        val directIntent = AppRepository.buildDirectLaunchIntent(app)
        if (directIntent != null) {
            try {
                startActivity(directIntent)
                finish()
                return
            } catch (_: ActivityNotFoundException) {
                // Fall back to PackageManager lookup below.
            } catch (_: SecurityException) {
                // Fall back to PackageManager lookup below.
            }
        }

        val fallbackIntent = packageManager.getLaunchIntentForPackage(app.packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        }
        if (fallbackIntent != null) {
            try {
                startActivity(fallbackIntent)
                repository.refreshInBackground(force = true)
                finish()
                return
            } catch (_: ActivityNotFoundException) {
                // Reset guard and refresh cache below.
            } catch (_: SecurityException) {
                // Reset guard and refresh cache below.
            }
        }

        isLaunchingApp = false
        repository.refreshInBackground(force = true)
    }
}

private data class FilteredState(
    val query: String,
    val apps: List<LaunchableApp>,
    val results: List<LaunchableApp>,
)

@Composable
private fun SearchScreen(
    repository: AppRepository,
    onDismiss: () -> Unit,
    onLaunchApp: (LaunchableApp) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val apps by repository.apps.collectAsState()
    var filteredState by remember {
        mutableStateOf(FilteredState(query = "", apps = apps, results = apps))
    }
    LaunchedEffect(apps, query) {
        if (query.isBlank()) {
            filteredState = FilteredState(query = query, apps = apps, results = apps)
        } else {
            val results = withContext(Dispatchers.Default) {
                repository.filter(apps, query)
            }
            filteredState = FilteredState(query = query, apps = apps, results = results)
        }
    }
    val filteredApps = if (query.isBlank()) apps else filteredState.results
    val isInitialFilterPending = query.isNotBlank() && filteredState.apps.isEmpty() && apps.isNotEmpty()
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current

    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
        keyboardController?.show()
        withContext(Dispatchers.IO) {
            repository.ensureLoaded()
        }
        repository.scheduleRefreshIfNeeded()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.45f))
            .clickable(
                indication = null,
                interactionSource = remember { MutableInteractionSource() },
                onClick = onDismiss,
            ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .clickable(
                    indication = null,
                    interactionSource = remember { MutableInteractionSource() },
                    onClick = {},
                ),
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(28.dp),
                color = Color.White,
                shadowElevation = 6.dp,
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester),
                    placeholder = { Text(text = stringResource(R.string.search_hint)) },
                    leadingIcon = {
                        Image(
                            painter = painterResource(R.drawable.ic_search),
                            contentDescription = null,
                            modifier = Modifier.size(22.dp),
                        )
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(28.dp),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { keyboardController?.hide() }),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = Color.Transparent,
                        unfocusedBorderColor = Color.Transparent,
                        focusedContainerColor = Color.White,
                        unfocusedContainerColor = Color.White,
                    ),
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                shape = RoundedCornerShape(20.dp),
                color = Color.White.copy(alpha = 0.96f),
            ) {
                if (filteredApps.isEmpty()) {
                    Text(
                        text = stringResource(
                            if (apps.isEmpty() || isInitialFilterPending) {
                                R.string.loading_apps
                            } else {
                                R.string.no_results
                            },
                        ),
                        modifier = Modifier.padding(20.dp),
                        color = Color(0xFF5F6368),
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(vertical = 8.dp),
                    ) {
                        items(filteredApps, key = { it.packageName }) { app ->
                            AppRow(
                                app = app,
                                repository = repository,
                                onClick = { onLaunchApp(app) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AppRow(
    app: LaunchableApp,
    repository: AppRepository,
    onClick: () -> Unit,
) {
    var iconBitmap by remember(app.packageName) {
        mutableStateOf(repository.peekIcon(app.packageName))
    }
    LaunchedEffect(app.packageName) {
        if (iconBitmap == null) {
            iconBitmap = withContext(Dispatchers.IO) {
                repository.loadIcon(app.packageName)
            }
        }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppIcon(bitmap = iconBitmap)
        Spacer(modifier = Modifier.width(14.dp))
        Text(
            text = app.label,
            style = MaterialTheme.typography.bodyLarge,
            color = Color(0xFF202124),
        )
    }
}

@Composable
private fun AppIcon(bitmap: ImageBitmap?) {
    if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = null,
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape),
        )
    } else {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(Color(0xFFE8EAED)),
        )
    }
}
