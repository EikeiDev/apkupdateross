package com.apkupdateross.ui.screen

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import com.apkupdateross.ui.component.TvAwareIconButton as IconButton
import com.apkupdateross.ui.component.TvAwareTextButton as TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.apkupdateross.R
import com.apkupdateross.data.fourpda.FourPdaTopicBinding
import com.apkupdateross.data.ui.AppInstalled
import com.apkupdateross.data.ui.AppsUiState
import com.apkupdateross.data.ui.Source
import com.apkupdateross.ui.component.AppScreen
import com.apkupdateross.ui.component.AppTopBar
import com.apkupdateross.ui.component.DefaultErrorScreen
import com.apkupdateross.ui.component.ExcludeAppStoreIcon
import com.apkupdateross.ui.component.ExcludeDisabledIcon
import com.apkupdateross.ui.component.ExcludeSystemIcon
import com.apkupdateross.ui.component.FourPdaTopicBindingDialog
import com.apkupdateross.ui.component.GridItem
import com.apkupdateross.ui.component.InstalledGrid
import com.apkupdateross.ui.component.InstalledItem
import com.apkupdateross.ui.component.LoadingGrid
import com.apkupdateross.ui.component.SourceIcon
import com.apkupdateross.ui.component.SwipeToIgnoreBox
import com.apkupdateross.ui.theme.ApkTheme
import com.apkupdateross.viewmodel.AppsSortMode
import com.apkupdateross.viewmodel.AppsViewModel
import kotlinx.coroutines.delay
import org.koin.androidx.compose.koinViewModel


@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppsScreen(
	viewModel: AppsViewModel = koinViewModel(),
	onCheckAppUpdates: ((String) -> Unit)? = null,
	onInstallLocalPackage: ((Uri) -> Unit)? = null
) {
	val state = viewModel.state.collectAsStateWithLifecycle().value
	val compactMode by viewModel.useCompactView.collectAsStateWithLifecycle()
	val expandCardsByDefault by viewModel.expandCardsByDefault.collectAsStateWithLifecycle()
	val portraitColumns by viewModel.portraitColumns.collectAsStateWithLifecycle()
	val landscapeColumns by viewModel.landscapeColumns.collectAsStateWithLifecycle()
	val swipeIgnoreEnabled by viewModel.swipeIgnoreEnabled.collectAsStateWithLifecycle()
	val swipeIgnoreDirection by viewModel.swipeIgnoreDirection.collectAsStateWithLifecycle()
	val sortMode by viewModel.sortMode.collectAsStateWithLifecycle()
	val fourPdaBindings by viewModel.fourPdaTopicBindings.collectAsStateWithLifecycle()
	val fourPdaEnabled by viewModel.use4pda.collectAsStateWithLifecycle()
	val ignoredAppSources by viewModel.ignoredAppSources.collectAsStateWithLifecycle()
	val exclusiveAppSources by viewModel.exclusiveAppSources.collectAsStateWithLifecycle()
	val bindAllProgress by viewModel.bindAllProgress.collectAsStateWithLifecycle()
	val context = LocalContext.current
	var pendingBackupApp by remember { mutableStateOf<AppInstalled?>(null) }
	var bindingTargetApp by remember { mutableStateOf<AppInstalled?>(null) }
	var sourceFilterTargetApp by remember { mutableStateOf<AppInstalled?>(null) }
	val requestStoragePermission = rememberStoragePermissionAction {
		pendingBackupApp?.let { viewModel.backupApk(it) }
		pendingBackupApp = null
	}
	val backupAction: (AppInstalled) -> Unit = { app ->
		pendingBackupApp = app
		requestStoragePermission()
	}
	val localPackageLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
		uri?.let { onInstallLocalPackage?.invoke(it) }
	}

	val (excludeSystem, excludeAppStore, excludeDisabled) = when (state) {
		is AppsUiState.Loading -> Triple(state.excludeSystem, state.excludeAppStore, state.excludeDisabled)
		is AppsUiState.Success -> Triple(state.excludeSystem, state.excludeAppStore, state.excludeDisabled)
		else -> Triple(false, false, false)
	}

	val searchQuery = when (state) {
		is AppsUiState.Loading -> state.searchQuery
		is AppsUiState.Success -> state.searchQuery
		else -> ""
	}

	var isSearchActive by remember { mutableStateOf(false) }

	AppScreen {
		AppsTopBar(viewModel, excludeSystem, excludeAppStore, excludeDisabled, isSearchActive, searchQuery, onSearchToggle = { isSearchActive = it })
		AppsQuickActionsRow(
			sortMode = sortMode,
			onSelectSortMode = viewModel::setSortMode,
			onPickLocalPackage = if (onInstallLocalPackage != null) {
				{ localPackageLauncher.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream", "application/zip", "*/*")) }
			} else null,
			onBindAllFourPda = if (fourPdaEnabled) {
				{ viewModel.bindAllFourPda() }
			} else null,
			isBindAllRunning = bindAllProgress != null && bindAllProgress?.phase != "done"
		)
		PullToRefreshBox(
			isRefreshing = state is AppsUiState.Loading,
			onRefresh = { viewModel.refresh() },
			modifier = Modifier.fillMaxSize()
		) {
			state.onLoading {
				LoadingGrid()
			}.onError {
				DefaultErrorScreen()
			}.onSuccess {
				InstalledGrid(
					compactMode = compactMode,
					portraitColumns = portraitColumns,
					landscapeColumns = landscapeColumns
				) {
					items(it.apps, key = { app -> app.packageName }) { app ->
						SwipeToIgnoreBox(
							confirmLabel = stringResource(R.string.hide_app_updates),
							onIgnore = { viewModel.ignore(app.packageName) },
							modifier = Modifier.animateItem(),
							enabled = swipeIgnoreEnabled && !app.ignored,
							swipeDirection = swipeIgnoreDirection,
							dismissOnIgnore = false,
							shape = ApkTheme.shapes.md
						) {
							if (compactMode) {
								GridItem(
									packageName = app.packageName,
									name = app.name,
									version = app.version,
									uri = null,
									isIgnored = app.ignored,
									onIgnore = { viewModel.ignore(app.packageName) },
									onClick = {
										val intent = context.packageManager.getLaunchIntentForPackage(app.packageName)
										if (intent != null) {
											context.startActivity(intent)
										}
									}
								)
							} else {
								val appBinding = if (fourPdaEnabled) fourPdaBindings[app.packageName] else null
								InstalledItem(
									app = app,
									compactMode = compactMode,
									defaultExpanded = expandCardsByDefault,
									onIgnore = { viewModel.ignore(app.packageName) },
									onCheckUpdate = onCheckAppUpdates,
									onBackupApk = backupAction,
									fourPdaBinding = appBinding,
									onBindFourPda = if (fourPdaEnabled) {
										{ bindingTargetApp = it }
									} else null,
									exclusiveSource = exclusiveAppSources[app.packageName],
									ignoredSourcesCount = ignoredAppSources[app.packageName].orEmpty().size,
									onConfigureSources = { sourceFilterTargetApp = it }
								)
							}
						}
					}
				}
			}
		}
	}

	sourceFilterTargetApp?.let { targetApp ->
		AppSourceFilterDialog(
			app = targetApp,
			allSources = remember { viewModel.getAvailableAppSources() },
			initialExclusiveSource = exclusiveAppSources[targetApp.packageName],
			initialIgnoredSources = ignoredAppSources[targetApp.packageName].orEmpty(),
			onDismiss = { sourceFilterTargetApp = null },
			onSave = { exclusive, ignored ->
				viewModel.saveAppSourceRules(targetApp.packageName, exclusive, ignored)
				sourceFilterTargetApp = null
			},
			onReset = {
				viewModel.clearAppSourceRules(targetApp.packageName)
				sourceFilterTargetApp = null
			}
		)
	}

	if (fourPdaEnabled) {
		bindingTargetApp?.let { targetApp ->
			val existing = fourPdaBindings[targetApp.packageName]
				?: FourPdaTopicBinding(packageName = targetApp.packageName)
			FourPdaTopicBindingDialog(
				initial = existing,
				appNameHint = targetApp.name,
				lockPackageName = true,
				onDetectTopic = viewModel::detectFourPdaTopic,
				onSearchTopics = viewModel::searchFourPdaTopics,
				onAutoMatch = viewModel::matchFourPdaTopic,
				onDismiss = { bindingTargetApp = null },
				onSave = { binding ->
					viewModel.saveFourPdaTopicBinding(binding)
					bindingTargetApp = null
				},
				onRemove = if (existing.topicId > 0L || existing.excluded) {
					{
						viewModel.removeFourPdaTopicBinding(targetApp.packageName)
						bindingTargetApp = null
					}
				} else null
			)
		}

		bindAllProgress?.let { progress ->
			val isDone = progress.phase == "done"
			AlertDialog(
				onDismissRequest = { if (isDone) viewModel.dismissBindAllFourPda() },
				title = { Text(stringResource(R.string.fourpda_bind_all_title)) },
				text = {
					Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
						val statusText = when {
							isDone -> stringResource(R.string.fourpda_bind_all_done, progress.totalApps)
							progress.phase == "checking_db" -> stringResource(R.string.fourpda_bind_all_checking_db, progress.totalApps)
							else -> stringResource(R.string.fourpda_bind_all_matching, progress.checkedApps, progress.totalApps)
						}
						Text(
							text = statusText,
							style = MaterialTheme.typography.bodyMedium,
							color = ApkTheme.colors.textPrimary
						)
						if (!isDone) {
							if (progress.phase == "checking_db" || progress.totalApps <= 0) {
								LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
							} else {
								LinearProgressIndicator(
									progress = { (progress.checkedApps.toFloat() / progress.totalApps).coerceIn(0f, 1f) },
									modifier = Modifier.fillMaxWidth()
								)
							}
							if (progress.currentAppName.isNotBlank()) {
								Text(
									text = progress.currentAppName,
									style = MaterialTheme.typography.bodySmall,
									color = ApkTheme.colors.textSecondary,
									maxLines = 1
								)
							}
						}
						Text(
							text = stringResource(
								R.string.fourpda_bind_all_stats,
								progress.alreadyInDbCount,
								progress.newlyMatchedCount,
								progress.skippedCount
							),
							style = MaterialTheme.typography.bodySmall,
							color = ApkTheme.colors.accent
						)
					}
				},
				confirmButton = {
					TextButton(
						onClick = {
							if (isDone) viewModel.dismissBindAllFourPda() else viewModel.cancelBindAllFourPda()
						}
					) {
						Text(stringResource(if (isDone) android.R.string.ok else R.string.fourpda_bind_all_stop))
					}
				}
			)
		}
	}
}

@Composable
private fun AppsQuickActionsRow(
	sortMode: AppsSortMode,
	onSelectSortMode: (AppsSortMode) -> Unit,
	onPickLocalPackage: (() -> Unit)?,
	onBindAllFourPda: (() -> Unit)? = null,
	isBindAllRunning: Boolean = false
) {
	var sortMenuExpanded by remember { mutableStateOf(false) }
	val sortLabel = when (sortMode) {
		AppsSortMode.NAME -> stringResource(R.string.sort_by_name)
		AppsSortMode.UPDATED_DESC -> stringResource(R.string.sort_by_updated)
		AppsSortMode.IGNORED_FIRST -> stringResource(R.string.sort_by_ignored)
	}
	LazyRow(
		modifier = Modifier.fillMaxWidth(),
		contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
		horizontalArrangement = Arrangement.spacedBy(8.dp),
		verticalAlignment = Alignment.CenterVertically
	) {
		item(key = "apps_sort") {
			Box {
				AssistChip(
					onClick = { sortMenuExpanded = true },
					label = { Text(sortLabel, style = MaterialTheme.typography.labelMedium) },
					trailingIcon = {
						Icon(
							Icons.Default.KeyboardArrowDown,
							contentDescription = null,
							modifier = Modifier.size(16.dp)
						)
					},
					colors = AssistChipDefaults.assistChipColors(
						containerColor = ApkTheme.colors.surfaceElevated,
						labelColor = ApkTheme.colors.textPrimary,
						trailingIconContentColor = ApkTheme.colors.textSecondary
					),
					border = AssistChipDefaults.assistChipBorder(
						enabled = true,
						borderColor = ApkTheme.colors.divider
					)
				)
				DropdownMenu(
					expanded = sortMenuExpanded,
					onDismissRequest = { sortMenuExpanded = false }
				) {
					listOf(
						AppsSortMode.NAME to R.string.sort_by_name,
						AppsSortMode.UPDATED_DESC to R.string.sort_by_updated,
						AppsSortMode.IGNORED_FIRST to R.string.sort_by_ignored
					).forEach { (mode, labelRes) ->
						DropdownMenuItem(
							text = { Text(stringResource(labelRes)) },
							trailingIcon = if (sortMode == mode) {
								{ Icon(Icons.Default.Check, contentDescription = null, tint = ApkTheme.colors.accent) }
							} else null,
							onClick = {
								onSelectSortMode(mode)
								sortMenuExpanded = false
							}
						)
					}
				}
			}
		}
		if (onPickLocalPackage != null) {
			item(key = "local_install") {
				AssistChip(
					onClick = onPickLocalPackage,
					label = { Text(stringResource(R.string.install_local_package_short), style = MaterialTheme.typography.labelMedium) },
					leadingIcon = {
						Icon(
							painter = painterResource(R.drawable.ic_install),
							contentDescription = null,
							modifier = Modifier.size(15.dp)
						)
					},
					colors = AssistChipDefaults.assistChipColors(
						containerColor = ApkTheme.colors.surfaceHighlight,
						labelColor = ApkTheme.colors.accent,
						leadingIconContentColor = ApkTheme.colors.accent
					),
					border = AssistChipDefaults.assistChipBorder(
						enabled = true,
						borderColor = ApkTheme.colors.accent.copy(alpha = 0.35f)
					)
				)
			}
		}
		if (onBindAllFourPda != null) {
			item(key = "bind_all_4pda") {
				AssistChip(
					onClick = onBindAllFourPda,
					enabled = !isBindAllRunning,
					label = { Text(stringResource(R.string.apps_bind_all_4pda), style = MaterialTheme.typography.labelMedium) },
					leadingIcon = {
						if (isBindAllRunning) {
							CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
						} else {
							Icon(
								imageVector = Icons.Default.Search,
								contentDescription = null,
								modifier = Modifier.size(15.dp)
							)
						}
					},
					colors = AssistChipDefaults.assistChipColors(
						containerColor = ApkTheme.colors.surfaceHighlight,
						labelColor = ApkTheme.colors.accent,
						leadingIconContentColor = ApkTheme.colors.accent
					),
					border = AssistChipDefaults.assistChipBorder(
						enabled = true,
						borderColor = ApkTheme.colors.accent.copy(alpha = 0.35f)
					)
				)
			}
		}
	}
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppsTopBar(
	viewModel: AppsViewModel,
	excludeSystem: Boolean,
	excludeAppStore: Boolean,
	excludeDisabled: Boolean,
	isSearchActive: Boolean,
	searchQuery: String,
	onSearchToggle: (Boolean) -> Unit
) {
	if (isSearchActive) {
		val focusRequester = remember { FocusRequester() }
		var localSearchText by rememberSaveable { mutableStateOf(searchQuery) }

		Row(
			modifier = Modifier
				.fillMaxWidth()
				.statusBarsPadding()
				.heightIn(min = 64.dp)
				.padding(horizontal = 16.dp, vertical = 10.dp),
			verticalAlignment = Alignment.CenterVertically,
			horizontalArrangement = Arrangement.spacedBy(8.dp)
		) {
			OutlinedTextField(
				value = localSearchText,
				onValueChange = { localSearchText = it },
				modifier = Modifier
					.weight(1f)
					.focusRequester(focusRequester),
				placeholder = { Text(stringResource(R.string.tab_search)) },
				singleLine = true,
				shape = ApkTheme.shapes.lg,
				colors = OutlinedTextFieldDefaults.colors(
					focusedBorderColor = ApkTheme.colors.accent.copy(alpha = 0.55f),
					unfocusedBorderColor = ApkTheme.colors.divider,
					focusedContainerColor = ApkTheme.colors.surfaceElevated,
					unfocusedContainerColor = ApkTheme.colors.surfaceElevated,
					focusedTextColor = ApkTheme.colors.textPrimary,
					unfocusedTextColor = ApkTheme.colors.textPrimary,
					focusedPlaceholderColor = ApkTheme.colors.textTertiary,
					unfocusedPlaceholderColor = ApkTheme.colors.textTertiary,
					cursorColor = ApkTheme.colors.accent
				)
			)
			IconButton(onClick = { 
				viewModel.onSearchQueryChange("")
				onSearchToggle(false) 
			}) {
				Icon(
					Icons.Filled.Close,
					contentDescription = stringResource(R.string.close_search),
					tint = ApkTheme.colors.textSecondary
				)
			}
		}

		LaunchedEffect(localSearchText) {
			if (localSearchText != searchQuery) {
				delay(100)
				viewModel.onSearchQueryChange(localSearchText)
			}
		}

		LaunchedEffect(isSearchActive) {
			if (isSearchActive) {
				focusRequester.requestFocus()
			}
		}
	} else {
		AppTopBar(
			title = stringResource(R.string.tab_apps)
		) {
			IconButton(onClick = { onSearchToggle(true) }) {
				Icon(Icons.Filled.Search, contentDescription = stringResource(R.string.tab_search))
			}
			IconButton(onClick = { viewModel.onSystemClick() }) {
				ExcludeSystemIcon(excludeSystem)
			}
			IconButton(onClick = { viewModel.onAppStoreClick() }) {
				ExcludeAppStoreIcon(excludeAppStore)
			}
			IconButton(onClick = { viewModel.onDisabledClick() }) {
				ExcludeDisabledIcon(excludeDisabled)
			}
		}
	}
}

@Composable
private fun AppSourceFilterDialog(
	app: AppInstalled,
	allSources: List<Source>,
	initialExclusiveSource: String?,
	initialIgnoredSources: List<String>,
	onDismiss: () -> Unit,
	onSave: (exclusiveSource: String?, ignoredSources: List<String>) -> Unit,
	onReset: () -> Unit
) {
	var exclusiveSource by remember(app.packageName) { mutableStateOf(initialExclusiveSource) }
	var ignoredSet by remember(app.packageName) { mutableStateOf(initialIgnoredSources.toSet()) }
	val hasChangesOrRules = !exclusiveSource.isNullOrBlank() || ignoredSet.isNotEmpty()

	AlertDialog(
		onDismissRequest = onDismiss,
		title = {
			Column {
				Text(stringResource(R.string.app_sources_dialog_title))
				Text(
					text = app.name.ifBlank { app.packageName },
					style = MaterialTheme.typography.bodySmall,
					color = ApkTheme.colors.textSecondary,
					maxLines = 1,
					overflow = TextOverflow.Ellipsis
				)
			}
		},
		text = {
			Column(
				modifier = Modifier.fillMaxWidth(),
				verticalArrangement = Arrangement.spacedBy(8.dp)
			) {
				Text(
					text = if (!exclusiveSource.isNullOrBlank()) {
						stringResource(R.string.app_sources_only_active, exclusiveSource!!)
					} else {
						stringResource(R.string.app_sources_dialog_desc)
					},
					style = MaterialTheme.typography.bodySmall,
					color = if (!exclusiveSource.isNullOrBlank()) ApkTheme.colors.accent else ApkTheme.colors.textSecondary
				)
				LazyColumn(
					modifier = Modifier
						.fillMaxWidth()
						.heightIn(max = 360.dp)
				) {
					items(allSources, key = { it.name }) { source ->
						val isExclusive = exclusiveSource?.equals(source.name, ignoreCase = true) == true
						val isEnabled = if (!exclusiveSource.isNullOrBlank()) {
							isExclusive
						} else {
							ignoredSet.none { it.equals(source.name, ignoreCase = true) }
						}
						Row(
							modifier = Modifier
								.fillMaxWidth()
								.clickable {
									if (!exclusiveSource.isNullOrBlank()) {
										// Switch from exclusive mode into custom checklist
										val nextIgnored = allSources
											.map { it.name }
											.filterNot { it.equals(exclusiveSource, ignoreCase = true) }
											.toMutableSet()
										if (isExclusive) {
											nextIgnored.add(source.name)
										} else {
											nextIgnored.removeAll { it.equals(source.name, ignoreCase = true) }
										}
										exclusiveSource = null
										ignoredSet = nextIgnored
									} else {
										ignoredSet = if (isEnabled) {
											ignoredSet + source.name
										} else {
											ignoredSet.filterNot { it.equals(source.name, ignoreCase = true) }.toSet()
										}
									}
								}
								.padding(vertical = 4.dp),
							verticalAlignment = Alignment.CenterVertically
						) {
							Checkbox(
								checked = isEnabled,
								onCheckedChange = null
							)
							Spacer(Modifier.width(6.dp))
							SourceIcon(source = source, modifier = Modifier.size(20.dp))
							Spacer(Modifier.width(8.dp))
							Text(
								text = source.name,
								style = MaterialTheme.typography.bodyMedium,
								color = if (isEnabled) ApkTheme.colors.textPrimary else ApkTheme.colors.textTertiary,
								modifier = Modifier.weight(1f),
								maxLines = 1,
								overflow = TextOverflow.Ellipsis
							)
							Surface(
								shape = ApkTheme.shapes.xs,
								color = if (isExclusive) ApkTheme.colors.accent.copy(alpha = 0.2f) else ApkTheme.colors.surfaceSecondary,
								border = BorderStroke(
									1.dp,
									if (isExclusive) ApkTheme.colors.accent else ApkTheme.colors.divider
								),
								modifier = Modifier.clickable {
									if (isExclusive) {
										exclusiveSource = null
										ignoredSet = emptySet()
									} else {
										exclusiveSource = source.name
										ignoredSet = emptySet()
									}
								}
							) {
								Text(
									text = stringResource(R.string.app_sources_only_button),
									style = MaterialTheme.typography.labelSmall,
									fontWeight = if (isExclusive) FontWeight.SemiBold else FontWeight.Normal,
									color = if (isExclusive) ApkTheme.colors.accent else ApkTheme.colors.textSecondary,
									modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
								)
							}
						}
						HorizontalDivider(color = ApkTheme.colors.divider.copy(alpha = 0.5f))
					}
				}
			}
		},
		confirmButton = {
			Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
				if (hasChangesOrRules) {
					TextButton(onClick = onReset) {
						Text(
							text = stringResource(R.string.app_sources_reset),
							color = ApkTheme.colors.error
						)
					}
				}
				TextButton(onClick = { onSave(exclusiveSource, ignoredSet.toList()) }) {
					Text(stringResource(R.string.settings_custom_repo_save))
				}
			}
		},
		dismissButton = {
			TextButton(onClick = onDismiss) {
				Text(stringResource(R.string.settings_custom_repo_cancel))
			}
		}
	)
}
