package org.koitharu.kotatsu.settings.sources.extensions

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dagger.hilt.android.AndroidEntryPoint
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.main.ui.nav.composeColorSchemeFromTheme
import org.koitharu.kotatsu.mihon.model.InstalledMihonExtension
import org.koitharu.kotatsu.mihon.model.MihonMangaSource
import org.koitharu.kotatsu.mihon.model.MihonRepoConfig
import org.koitharu.kotatsu.mihon.model.MihonRepoExtension
import android.graphics.BitmapFactory
import java.io.File

@AndroidEntryPoint
class MihonExtensionsActivity : AppCompatActivity() {

	private val viewModel by viewModels<MihonExtensionsViewModel>()

	private val pickApkLauncher = registerForActivityResult(
		ActivityResultContracts.OpenDocument(),
	) { uri ->
		if (uri != null) {
			viewModel.installLocalApk(uri)
		}
	}

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		enableEdgeToEdge()
		setContent {
			val colorScheme = composeColorSchemeFromTheme(this, isSystemInDarkTheme())
			MaterialTheme(colorScheme = colorScheme) {
				MihonExtensionsScreen(
					viewModel = viewModel,
					onBack = { finish() },
					onPickLocalApk = {
						pickApkLauncher.launch(
							arrayOf("application/vnd.android.package-archive", "application/octet-stream", "*/*"),
						)
					},
					onOpenSourceSettings = { source ->
						startActivity(AppRouter.sourceSettingsIntent(this, source))
					},
					onSharedUninstall = { pkgName ->
						val uri = Uri.fromParts("package", pkgName, null)
						val action = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
							Intent.ACTION_DELETE
						} else {
							@Suppress("DEPRECATION")
							Intent.ACTION_UNINSTALL_PACKAGE
						}
						startActivity(Intent(action, uri))
					},
				)
			}
		}
	}
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MihonExtensionsScreen(
	viewModel: MihonExtensionsViewModel,
	onBack: () -> Unit,
	onPickLocalApk: () -> Unit,
	onOpenSourceSettings: (MihonMangaSource) -> Unit,
	onSharedUninstall: (String) -> Unit,
) {
	val state by viewModel.uiState.collectAsState()
	val context = LocalContext.current
	val snackbarHostState = remember { SnackbarHostState() }
	var selectedTab by rememberSaveable { mutableIntStateOf(if (state.installedExtensions.isEmpty() && state.repos.isNotEmpty()) 1 else 0) }
	var showReposDialog by rememberSaveable { mutableStateOf(false) }
	var sourceSettingsPickerFor by remember { mutableStateOf<InstalledMihonExtension?>(null) }

	LaunchedEffect(state.statusMessage, state.errorMessage) {
		val msg = state.errorMessage ?: when (val status = state.statusMessage) {
			null -> null
			MihonExtensionsViewModel.REFRESH_OK_MARKER -> context.getString(R.string.mihon_repos_refreshed)
			else -> when {
				status.startsWith(MihonExtensionsViewModel.INSTALLED_PREFIX) ->
					context.getString(R.string.mihon_installed_ext, status.removePrefix(MihonExtensionsViewModel.INSTALLED_PREFIX))
				status.startsWith(MihonExtensionsViewModel.UNINSTALLED_PREFIX) ->
					context.getString(R.string.mihon_uninstalled_ext, status.removePrefix(MihonExtensionsViewModel.UNINSTALLED_PREFIX))
				else -> status
			}
		}
		if (msg != null) {
			snackbarHostState.showSnackbar(msg)
			viewModel.clearMessages()
		}
	}

	Scaffold(
		snackbarHost = { SnackbarHost(snackbarHostState) },
		topBar = {
			TopAppBar(
				title = {
					Text(
						text = stringResource(R.string.mihon_extensions_title),
						maxLines = 1,
						overflow = TextOverflow.Ellipsis,
					)
				},
				navigationIcon = {
					IconButton(onClick = onBack) {
						Icon(
							painter = painterResource(R.drawable.ic_arrow_back),
							contentDescription = null,
						)
					}
				},
				actions = {
					IconButton(
						onClick = { viewModel.refreshRepos() },
						enabled = !state.isRefreshingRepos,
					) {
						Icon(
							painter = painterResource(R.drawable.ic_sync),
							contentDescription = stringResource(R.string.refresh),
						)
					}
					IconButton(onClick = onPickLocalApk) {
						Icon(
							painter = painterResource(R.drawable.ic_folder_file),
							contentDescription = stringResource(R.string.mihon_install_local_apk),
						)
					}
					TextButton(onClick = { showReposDialog = true }) {
						Text("Repo (${state.repos.size})")
					}
				},
			)
		},
	) { innerPadding ->
		Column(
			modifier = Modifier
				.fillMaxSize()
				.padding(innerPadding),
		) {
			if (state.isRefreshingRepos || state.isAddingRepo) {
				LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
			}

			TabRow(selectedTabIndex = selectedTab) {
				Tab(
					selected = selectedTab == 0,
					onClick = { selectedTab = 0 },
					text = {
						Text("${stringResource(R.string.mihon_tab_installed)} (${state.installedExtensions.size})")
					},
				)
				Tab(
					selected = selectedTab == 1,
					onClick = { selectedTab = 1 },
					text = {
						Text("${stringResource(R.string.mihon_tab_browse)} (${state.repoExtensions.size})")
					},
				)
			}

			when (selectedTab) {
				0 -> InstalledExtensionsTab(
					extensions = state.installedExtensions,
					repoByPkg = state.repoByPkg,
					installingPkgs = state.installingPkgs,
					onOpenSettings = { ext ->
						if (ext.sources.size == 1) {
							onOpenSourceSettings(ext.sources.first())
						} else if (ext.sources.size > 1) {
							sourceSettingsPickerFor = ext
						}
					},
					onUpdate = { repoExt -> viewModel.installExtension(repoExt) },
					onUninstall = { ext -> viewModel.uninstallExtension(ext, onSharedUninstall) },
					onBrowseRepos = { selectedTab = 1 },
				)

				1 -> BrowseReposTab(
					state = state,
					onSearchChange = viewModel::setSearchQuery,
					onSelectLang = viewModel::setLanguageFilter,
					onInstall = viewModel::installExtension,
					onQuickAddKeiyoushi = { viewModel.addRepo(MihonExtensionsViewModel.KEIYOUSHI_REPO_URL) },
					onOpenManageRepos = { showReposDialog = true },
				)
			}
		}
	}

	if (showReposDialog) {
		ManageReposDialog(
			repos = state.repos,
			isAdding = state.isAddingRepo,
			onAddRepo = { url -> viewModel.addRepo(url) },
			onRemoveRepo = { url -> viewModel.removeRepo(url) },
			onDismiss = { showReposDialog = false },
		)
	}

	sourceSettingsPickerFor?.let { ext ->
		AlertDialog(
			onDismissRequest = { sourceSettingsPickerFor = null },
			title = { Text(stringResource(R.string.mihon_choose_source_settings)) },
			text = {
				LazyColumn {
					items(ext.sources, key = { it.sourceId }) { src ->
						Row(
							modifier = Modifier
								.fillMaxWidth()
								.clickable {
									sourceSettingsPickerFor = null
									onOpenSourceSettings(src)
								}
								.padding(vertical = 10.dp, horizontal = 4.dp),
							verticalAlignment = Alignment.CenterVertically,
						) {
							Column(modifier = Modifier.weight(1f)) {
								Text(
									text = src.title,
									style = MaterialTheme.typography.bodyLarge,
								)
								if (src.lang.isNotEmpty()) {
									Text(
										text = src.lang.uppercase(),
										style = MaterialTheme.typography.bodySmall,
										color = MaterialTheme.colorScheme.onSurfaceVariant,
									)
								}
							}
						}
					}
				}
			},
			confirmButton = {},
			dismissButton = {
				TextButton(onClick = { sourceSettingsPickerFor = null }) {
					Text(stringResource(R.string.close))
				}
			},
		)
	}
}

@Composable
private fun InstalledExtensionsTab(
	extensions: List<InstalledMihonExtension>,
	repoByPkg: Map<String, MihonRepoExtension>,
	installingPkgs: Set<String>,
	onOpenSettings: (InstalledMihonExtension) -> Unit,
	onUpdate: (MihonRepoExtension) -> Unit,
	onUninstall: (InstalledMihonExtension) -> Unit,
	onBrowseRepos: () -> Unit,
) {
	if (extensions.isEmpty()) {
		Box(
			modifier = Modifier
				.fillMaxSize()
				.padding(24.dp),
			contentAlignment = Alignment.Center,
		) {
			Column(horizontalAlignment = Alignment.CenterHorizontally) {
				Text(
					text = stringResource(R.string.mihon_no_installed_extensions),
					style = MaterialTheme.typography.bodyLarge,
					color = MaterialTheme.colorScheme.onSurfaceVariant,
				)
				Spacer(modifier = Modifier.height(16.dp))
				Button(onClick = onBrowseRepos) {
					Text(stringResource(R.string.mihon_tab_browse))
				}
			}
		}
		return
	}

	LazyColumn(
		modifier = Modifier.fillMaxSize(),
		contentPadding = PaddingValues(12.dp),
		verticalArrangement = Arrangement.spacedBy(8.dp),
	) {
		items(extensions, key = { it.pkgName }) { ext ->
			val repoExt = repoByPkg[ext.pkgName]
			val hasUpdate = repoExt != null && repoExt.versionCode > ext.versionCode && repoExt.apkUrl.isNotBlank()
			val isUpdating = ext.pkgName in installingPkgs

			Card(
				modifier = Modifier.fillMaxWidth(),
				colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
			) {
				Row(
					modifier = Modifier
						.fillMaxWidth()
						.padding(12.dp),
					verticalAlignment = Alignment.CenterVertically,
				) {
					ExtensionIcon(pkgName = ext.pkgName)
					Spacer(modifier = Modifier.width(12.dp))
					Column(modifier = Modifier.weight(1f)) {
						Row(verticalAlignment = Alignment.CenterVertically) {
							Text(
								text = ext.name,
								style = MaterialTheme.typography.titleMedium,
								fontWeight = FontWeight.SemiBold,
								maxLines = 1,
								overflow = TextOverflow.Ellipsis,
								modifier = Modifier.weight(1f, fill = false),
							)
							if (ext.isNsfw) {
								Spacer(modifier = Modifier.width(6.dp))
								SmallBadge(text = "18+", isAlert = true)
							}
						}
						Spacer(modifier = Modifier.height(2.dp))
						val langLabel = ext.lang.uppercase().ifEmpty { "MULTI" }
						Text(
							text = "v${ext.versionName} • $langLabel • ${stringResource(R.string.mihon_sources_count, ext.sources.size)} • ${
								stringResource(if (ext.isPrivate) R.string.mihon_in_app_badge else R.string.mihon_system_badge)
							}",
							style = MaterialTheme.typography.bodySmall,
							color = MaterialTheme.colorScheme.onSurfaceVariant,
						)
						if (ext.loadError != null) {
							Spacer(modifier = Modifier.height(4.dp))
							Text(
								text = ext.loadError,
								style = MaterialTheme.typography.bodySmall,
								color = MaterialTheme.colorScheme.error,
								maxLines = 2,
								overflow = TextOverflow.Ellipsis,
							)
						}
					}

					if (isUpdating) {
						CircularProgressIndicator(
							modifier = Modifier
								.padding(horizontal = 8.dp)
								.size(24.dp),
							strokeWidth = 2.dp,
						)
					} else if (hasUpdate && repoExt != null) {
						TextButton(onClick = { onUpdate(repoExt) }) {
							Text(stringResource(R.string.update))
						}
					}

					if (ext.sources.isNotEmpty()) {
						IconButton(onClick = { onOpenSettings(ext) }) {
							Icon(
								painter = painterResource(R.drawable.ic_settings),
								contentDescription = stringResource(R.string.settings),
							)
						}
					}

					IconButton(onClick = { onUninstall(ext) }) {
						Icon(
							painter = painterResource(R.drawable.ic_delete),
							contentDescription = stringResource(R.string.delete),
						)
					}
				}
			}
		}
	}
}

@Composable
private fun BrowseReposTab(
	state: MihonExtensionsUiState,
	onSearchChange: (String) -> Unit,
	onSelectLang: (String?) -> Unit,
	onInstall: (MihonRepoExtension) -> Unit,
	onQuickAddKeiyoushi: () -> Unit,
	onOpenManageRepos: () -> Unit,
) {
	if (state.repos.isEmpty()) {
		Box(
			modifier = Modifier
				.fillMaxSize()
				.padding(24.dp),
			contentAlignment = Alignment.Center,
		) {
			Column(
				horizontalAlignment = Alignment.CenterHorizontally,
				verticalArrangement = Arrangement.spacedBy(12.dp),
			) {
				Text(
					text = stringResource(R.string.mihon_no_repos_configured),
					style = MaterialTheme.typography.bodyLarge,
					color = MaterialTheme.colorScheme.onSurfaceVariant,
				)
				Button(
					onClick = onQuickAddKeiyoushi,
					enabled = !state.isAddingRepo,
				) {
					Text(stringResource(R.string.mihon_add_keiyoushi_quick))
				}
				OutlinedButton(onClick = onOpenManageRepos) {
					Text(stringResource(R.string.mihon_manage_repos))
				}
			}
		}
		return
	}

	Column(modifier = Modifier.fillMaxSize()) {
		OutlinedTextField(
			value = state.searchQuery,
			onValueChange = onSearchChange,
			modifier = Modifier
				.fillMaxWidth()
				.padding(horizontal = 12.dp, vertical = 8.dp),
			placeholder = { Text(stringResource(R.string.mihon_search_extensions)) },
			singleLine = true,
			trailingIcon = {
				if (state.searchQuery.isNotEmpty()) {
					IconButton(onClick = { onSearchChange("") }) {
						Icon(
							painter = painterResource(R.drawable.ic_clear_all),
							contentDescription = null,
						)
					}
				}
			},
		)

		if (state.availableLanguages.isNotEmpty()) {
			LazyRow(
				contentPadding = PaddingValues(horizontal = 12.dp),
				horizontalArrangement = Arrangement.spacedBy(8.dp),
			) {
				items(state.availableLanguages, key = { it }) { lang ->
					FilterChip(
						selected = state.selectedLang == lang,
						onClick = { onSelectLang(lang) },
						label = { Text(lang.uppercase()) },
					)
				}
			}
			Spacer(modifier = Modifier.height(6.dp))
		}

		LazyColumn(
			modifier = Modifier.fillMaxSize(),
			contentPadding = PaddingValues(12.dp),
			verticalArrangement = Arrangement.spacedBy(8.dp),
		) {
			items(state.repoExtensions, key = { it.pkgName }) { ext ->
				val installed = state.installedByPkg[ext.pkgName]
				val isInstalling = ext.pkgName in state.installingPkgs
				val canUpdate = installed != null && ext.versionCode > installed.versionCode

				Card(
					modifier = Modifier.fillMaxWidth(),
					colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
				) {
					Row(
						modifier = Modifier
							.fillMaxWidth()
							.padding(12.dp),
						verticalAlignment = Alignment.CenterVertically,
					) {
						ExtensionIcon(pkgName = ext.pkgName)
						Spacer(modifier = Modifier.width(12.dp))
						Column(modifier = Modifier.weight(1f)) {
							Row(verticalAlignment = Alignment.CenterVertically) {
								Text(
									text = ext.name,
									style = MaterialTheme.typography.titleMedium,
									fontWeight = FontWeight.SemiBold,
									maxLines = 1,
									overflow = TextOverflow.Ellipsis,
									modifier = Modifier.weight(1f, fill = false),
								)
								if (ext.isNsfw) {
									Spacer(modifier = Modifier.width(6.dp))
									SmallBadge(text = "18+", isAlert = true)
								}
							}
							Spacer(modifier = Modifier.height(2.dp))
							val langLabel = ext.lang.uppercase().ifEmpty { "MULTI" }
							Text(
								text = "v${ext.versionName} • $langLabel • ${stringResource(R.string.mihon_sources_count, ext.sources.size)}",
								style = MaterialTheme.typography.bodySmall,
								color = MaterialTheme.colorScheme.onSurfaceVariant,
							)
						}

						Spacer(modifier = Modifier.width(8.dp))

						when {
							isInstalling -> {
								CircularProgressIndicator(
									modifier = Modifier.size(24.dp),
									strokeWidth = 2.dp,
								)
							}

							installed == null -> {
								Button(onClick = { onInstall(ext) }) {
									Text(stringResource(R.string.install))
								}
							}

							canUpdate -> {
								Button(onClick = { onInstall(ext) }) {
									Text(stringResource(R.string.update))
								}
							}

							else -> {
								OutlinedButton(onClick = { onInstall(ext) }) {
									Text(stringResource(R.string.installed))
								}
							}
						}
					}
				}
			}
		}
	}
}

@Composable
private fun ManageReposDialog(
	repos: List<MihonRepoConfig>,
	isAdding: Boolean,
	onAddRepo: (String) -> Unit,
	onRemoveRepo: (String) -> Unit,
	onDismiss: () -> Unit,
) {
	var urlInput by rememberSaveable { mutableStateOf("") }

	AlertDialog(
		onDismissRequest = onDismiss,
		title = { Text(stringResource(R.string.mihon_manage_repos)) },
		text = {
			Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
				OutlinedTextField(
					value = urlInput,
					onValueChange = { urlInput = it },
					label = { Text(stringResource(R.string.mihon_repo_url_hint)) },
					singleLine = true,
					modifier = Modifier.fillMaxWidth(),
				)
				Row(
					modifier = Modifier.fillMaxWidth(),
					horizontalArrangement = Arrangement.SpaceBetween,
					verticalAlignment = Alignment.CenterVertically,
				) {
					SuggestionChip(
						onClick = { urlInput = MihonExtensionsViewModel.KEIYOUSHI_REPO_URL },
						label = { Text(stringResource(R.string.mihon_add_keiyoushi_quick)) },
					)
					Button(
						onClick = {
							val candidate = urlInput.trim()
							if (candidate.isNotEmpty()) {
								onAddRepo(candidate)
								urlInput = ""
							}
						},
						enabled = urlInput.isNotBlank() && !isAdding,
					) {
						Text(stringResource(R.string.add))
					}
				}

				if (repos.isNotEmpty()) {
					HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
					LazyColumn(modifier = Modifier.height(180.dp)) {
						items(repos, key = { it.url }) { repo ->
							Row(
								modifier = Modifier
									.fillMaxWidth()
									.padding(vertical = 4.dp),
								verticalAlignment = Alignment.CenterVertically,
							) {
								Column(modifier = Modifier.weight(1f)) {
									Text(
										text = repo.name.ifBlank { repo.url },
										style = MaterialTheme.typography.bodyMedium,
										fontWeight = FontWeight.Medium,
										maxLines = 1,
										overflow = TextOverflow.Ellipsis,
									)
									Text(
										text = "${repo.extensionCount} ext • ${repo.url}",
										style = MaterialTheme.typography.bodySmall,
										color = MaterialTheme.colorScheme.onSurfaceVariant,
										maxLines = 1,
										overflow = TextOverflow.Ellipsis,
									)
								}
								IconButton(onClick = { onRemoveRepo(repo.url) }) {
									Icon(
										painter = painterResource(R.drawable.ic_delete),
										contentDescription = stringResource(R.string.delete),
									)
								}
							}
						}
					}
				}
			}
		},
		confirmButton = {
			TextButton(onClick = onDismiss) {
				Text(stringResource(R.string.close))
			}
		},
	)
}

@Composable
private fun ExtensionIcon(pkgName: String) {
	val context = LocalContext.current
	val bitmap = remember(pkgName) {
		val iconFile = File(File(context.filesDir, "mihon_icons"), "$pkgName.png")
		if (iconFile.isFile) BitmapFactory.decodeFile(iconFile.absolutePath)?.asImageBitmap() else null
	}
	if (bitmap != null) {
		Image(
			bitmap = bitmap,
			contentDescription = null,
			modifier = Modifier
				.size(40.dp)
				.clip(RoundedCornerShape(8.dp)),
		)
	} else {
		Box(
			modifier = Modifier
				.size(40.dp)
				.clip(RoundedCornerShape(8.dp))
				.background(MaterialTheme.colorScheme.surfaceVariant),
			contentAlignment = Alignment.Center,
		) {
			Icon(
				painter = painterResource(R.drawable.ic_extension),
				contentDescription = null,
				tint = MaterialTheme.colorScheme.onSurfaceVariant,
				modifier = Modifier.size(24.dp),
			)
		}
	}
}

@Composable
private fun SmallBadge(text: String, isAlert: Boolean) {
	val bg = if (isAlert) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer
	val fg = if (isAlert) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer
	Box(
		modifier = Modifier
			.clip(RoundedCornerShape(4.dp))
			.background(bg)
			.padding(horizontal = 5.dp, vertical = 1.dp),
	) {
		Text(
			text = text,
			style = MaterialTheme.typography.labelSmall,
			color = fg,
		)
	}
}
