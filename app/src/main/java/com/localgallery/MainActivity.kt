package com.localgallery

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import com.localgallery.ui.compare.DuplicatesViewModel
import com.localgallery.ui.conflicts.ConflictsViewModel
import com.localgallery.ui.gallery.GalleryViewModel
import com.localgallery.ui.navigation.AppRoot
import com.localgallery.ui.settings.FolderSelectionViewModel
import com.localgallery.ui.settings.RecentlyDeletedViewModel
import com.localgallery.ui.settings.SettingsViewModel
import com.localgallery.ui.theme.LocalGalleryTheme

class MainActivity : ComponentActivity() {

    private val viewModel: GalleryViewModel by viewModels {
        GalleryViewModel.Factory(
            (application as LocalGalleryApp).container.repository,
            (application as LocalGalleryApp).container.syncController,
            (application as LocalGalleryApp).container.viewPrefsStore,
            (application as LocalGalleryApp).container.albumEditor,
        )
    }

    private val folderViewModel: FolderSelectionViewModel by viewModels {
        FolderSelectionViewModel.Factory(
            (application as LocalGalleryApp).container.repository,
            (application as LocalGalleryApp).container.nasRepository,
            (application as LocalGalleryApp).container.syncController,
        )
    }

    private val duplicatesViewModel: DuplicatesViewModel by viewModels {
        DuplicatesViewModel.Factory((application as LocalGalleryApp).container.repository)
    }

    private val conflictsViewModel: ConflictsViewModel by viewModels {
        ConflictsViewModel.Factory(
            (application as LocalGalleryApp).container.syncController,
            (application as LocalGalleryApp).container.repository,
            java.io.File(cacheDir, "conflict"),
        )
    }

    private val deletedViewModel: RecentlyDeletedViewModel by viewModels {
        RecentlyDeletedViewModel.Factory((application as LocalGalleryApp).container.syncController)
    }

    private val settingsViewModel: SettingsViewModel by viewModels {
        SettingsViewModel.Factory((application as LocalGalleryApp).container.nasRepository)
    }

    @OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The gallery is always dark, so keep the system bar icons light regardless of the device theme.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        setContent {
            LocalGalleryTheme {
                AppRoot(
                    viewModel = viewModel,
                    settingsViewModel = settingsViewModel,
                    folderViewModel = folderViewModel,
                    deletedViewModel = deletedViewModel,
                    duplicatesViewModel = duplicatesViewModel,
                    conflictsViewModel = conflictsViewModel,
                    windowSizeClass = calculateWindowSizeClass(this),
                )
            }
        }
    }
}
