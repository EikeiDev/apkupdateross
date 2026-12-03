package com.apkupdateross.ui.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.apkupdateross.R
import com.apkupdateross.data.fourpda.FourPdaCrawlerTopic
import com.apkupdateross.data.fourpda.FourPdaMatchResultItem
import com.apkupdateross.data.fourpda.FourPdaTopicBinding
import com.apkupdateross.repository.parseFourPdaTopicId
import com.apkupdateross.ui.component.TvAwareTextButton as TextButton
import com.apkupdateross.ui.theme.ApkTheme
import kotlinx.coroutines.delay

@Composable
fun FourPdaTopicBindingDialog(
    initial: FourPdaTopicBinding,
    appNameHint: String = "",
    lockPackageName: Boolean = false,
    onDetectTopic: suspend (String) -> FourPdaCrawlerTopic?,
    onSearchTopics: suspend (String) -> List<FourPdaCrawlerTopic>,
    onAutoMatch: (suspend (String, String) -> FourPdaMatchResultItem?)? = null,
    onDismiss: () -> Unit,
    onSave: (FourPdaTopicBinding) -> Unit,
    onRemove: (() -> Unit)? = null
) {
    var topicInput by remember(initial) {
        mutableStateOf(
            if (initial.topicId > 0L) "https://4pda.to/forum/index.php?showtopic=${initial.topicId}" else ""
        )
    }
    var userEditedTopic by remember(initial) { mutableStateOf(false) }
    var searchQuery by remember(initial, appNameHint) {
        mutableStateOf(if (initial.topicId <= 0L && !initial.excluded) appNameHint.trim() else "")
    }
    var searchResults by remember(initial) { mutableStateOf<List<FourPdaCrawlerTopic>>(emptyList()) }
    var searching by remember(initial) { mutableStateOf(false) }
    var searchCompleted by remember(initial) { mutableStateOf(false) }
    var autoMatching by remember(initial) { mutableStateOf(false) }
    var matchHintRes by remember(initial) { mutableStateOf<Int?>(null) }
    var manualSearchArmed by remember(initial) {
        mutableStateOf(onAutoMatch == null || initial.topicId > 0L || initial.excluded || initial.packageName.isBlank())
    }

    var packageName by remember(initial) { mutableStateOf(initial.packageName) }
    var topicTitle by remember(initial) { mutableStateOf(initial.topicTitle) }
    var fileFilter by remember(initial) { mutableStateOf(initial.fileFilter) }
    var detecting by remember(initial) { mutableStateOf(false) }

    LaunchedEffect(initial.packageName, initial.topicId, initial.excluded, onAutoMatch) {
        if (onAutoMatch == null || initial.topicId > 0L || initial.excluded || initial.packageName.isBlank()) {
            return@LaunchedEffect
        }
        autoMatching = true
        val match = onAutoMatch(initial.packageName, appNameHint)
        autoMatching = false
        if (match != null) {
            if (match.candidates.isNotEmpty()) {
                searchResults = match.candidates
                searchCompleted = true
            }
            val matched = match.matchedTopic
            if (matched != null && !userEditedTopic) {
                topicInput = "https://4pda.to/forum/index.php?showtopic=${matched.topicId}"
                topicTitle = matched.title
                matchHintRes = when {
                    match.alreadyIndexed -> R.string.fourpda_match_in_db
                    match.confidence == "exact_package" -> R.string.fourpda_match_by_package
                    match.confidence == "exact_title" -> R.string.fourpda_match_by_title
                    else -> R.string.fourpda_match_candidate
                }
            } else if (match.candidates.isEmpty()) {
                manualSearchArmed = true
            }
        } else {
            manualSearchArmed = true
        }
    }

    LaunchedEffect(topicInput) {
        val parsedId = parseFourPdaTopicId(topicInput) ?: return@LaunchedEffect
        if (parsedId == initial.topicId && topicTitle.isNotBlank() && packageName.isNotBlank()) {
            return@LaunchedEffect
        }
        if (topicTitle.isNotBlank() && !userEditedTopic) {
            return@LaunchedEffect
        }
        delay(350)
        detecting = true
        val detected = onDetectTopic(topicInput)
        detecting = false
        if (detected != null) {
            topicTitle = detected.title
            if (packageName.isBlank() && !lockPackageName) {
                detected.packageNames.firstOrNull()?.let { packageName = it }
            }
        }
    }

    LaunchedEffect(searchQuery, manualSearchArmed) {
        if (!manualSearchArmed) return@LaunchedEffect
        val q = searchQuery.trim()
        if (q.length < 2) {
            searchResults = emptyList()
            searching = false
            searchCompleted = false
            return@LaunchedEffect
        }
        delay(400)
        searching = true
        searchResults = onSearchTopics(q)
        searching = false
        searchCompleted = true
    }

    val topicId = parseFourPdaTopicId(topicInput) ?: 0L
    val canSave = topicId > 0L && packageName.trim().isNotEmpty() && !detecting

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text(stringResource(R.string.fourpda_topic_add))
                if (appNameHint.isNotBlank()) {
                    Text(
                        text = appNameHint,
                        style = MaterialTheme.typography.bodySmall,
                        color = ApkTheme.colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (initial.excluded) {
                    Surface(
                        shape = ApkTheme.shapes.sm,
                        color = ApkTheme.colors.surfaceHighlight,
                        border = BorderStroke(1.dp, ApkTheme.colors.accent.copy(alpha = 0.3f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = stringResource(R.string.fourpda_topic_excluded_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = ApkTheme.colors.textPrimary,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }

                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = {
                        searchQuery = it
                        manualSearchArmed = true
                    },
                    label = { Text(stringResource(R.string.fourpda_topic_search_label)) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Filled.Search,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                if (autoMatching || searching) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = stringResource(
                                if (autoMatching) R.string.fourpda_match_auto_loading
                                else R.string.fourpda_topic_searching
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = ApkTheme.colors.textSecondary
                        )
                    }
                } else if (matchHintRes != null) {
                    Text(
                        text = stringResource(matchHintRes!!),
                        style = MaterialTheme.typography.labelSmall,
                        color = ApkTheme.colors.accent
                    )
                }
                if (!autoMatching && !searching && searchResults.isNotEmpty()) {
                    Surface(
                        shape = ApkTheme.shapes.sm,
                        color = ApkTheme.colors.surfaceSecondary,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            searchResults.take(6).forEachIndexed { index, topic ->
                                if (index > 0) {
                                    HorizontalDivider(color = ApkTheme.colors.divider)
                                }
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            userEditedTopic = false
                                            topicInput = "https://4pda.to/forum/index.php?showtopic=${topic.topicId}"
                                            topicTitle = topic.title
                                            if (!lockPackageName && packageName.isBlank()) {
                                                topic.packageNames.firstOrNull()?.let { packageName = it }
                                            }
                                            searchResults = emptyList()
                                            searchCompleted = false
                                        }
                                        .padding(horizontal = 10.dp, vertical = 8.dp)
                                ) {
                                    Text(
                                        text = topic.title.ifBlank { "4PDA #${topic.topicId}" },
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = ApkTheme.colors.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    val verPart = topic.latestVersion.ifBlank { topic.headerVersion }
                                        .takeIf { it.isNotBlank() }?.let { " • v$it" }.orEmpty()
                                    Text(
                                        text = "#${topic.topicId}$verPart",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = ApkTheme.colors.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                } else if (searchCompleted && searchQuery.trim().length >= 2) {
                    Text(
                        text = stringResource(R.string.fourpda_topic_search_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = ApkTheme.colors.textSecondary
                    )
                }

                OutlinedTextField(
                    value = topicInput,
                    onValueChange = {
                        userEditedTopic = true
                        matchHintRes = null
                        topicInput = it
                    },
                    label = { Text(stringResource(R.string.fourpda_topic_url_label)) },
                    placeholder = { Text("https://4pda.to/forum/index.php?showtopic=...") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                if (detecting) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = stringResource(R.string.fourpda_topic_detecting),
                            style = MaterialTheme.typography.bodySmall,
                            color = ApkTheme.colors.textSecondary
                        )
                    }
                } else if (topicTitle.isNotBlank()) {
                    Text(
                        text = topicTitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = ApkTheme.colors.accent
                    )
                }

                OutlinedTextField(
                    value = packageName,
                    onValueChange = { if (!lockPackageName) packageName = it },
                    enabled = !lockPackageName,
                    label = { Text(stringResource(R.string.settings_custom_repo_package)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = fileFilter,
                    onValueChange = { fileFilter = it },
                    label = { Text(stringResource(R.string.fourpda_topic_filter_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                if (packageName.trim().isNotEmpty() && !initial.excluded) {
                    Surface(
                        shape = ApkTheme.shapes.sm,
                        color = ApkTheme.colors.surfaceSecondary,
                        border = BorderStroke(1.dp, ApkTheme.colors.divider),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                onSave(
                                    FourPdaTopicBinding(
                                        packageName = packageName.trim(),
                                        topicId = 0L,
                                        topicTitle = "",
                                        fileFilter = "",
                                        excluded = true
                                    )
                                )
                            }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_visible_off),
                                contentDescription = null,
                                tint = ApkTheme.colors.textSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.fourpda_no_topic),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = ApkTheme.colors.textPrimary
                                )
                                Text(
                                    text = stringResource(R.string.fourpda_no_topic_desc),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = ApkTheme.colors.textSecondary
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (onRemove != null && (initial.topicId > 0L || initial.excluded)) {
                    TextButton(onClick = onRemove) {
                        Text(
                            text = stringResource(R.string.settings_repository_delete),
                            color = ApkTheme.colors.error
                        )
                    }
                }
                TextButton(
                    enabled = canSave,
                    onClick = {
                        onSave(
                            FourPdaTopicBinding(
                                packageName = packageName.trim(),
                                topicId = topicId,
                                topicTitle = topicTitle.trim(),
                                fileFilter = fileFilter.trim(),
                                excluded = false
                            )
                        )
                    }
                ) {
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
