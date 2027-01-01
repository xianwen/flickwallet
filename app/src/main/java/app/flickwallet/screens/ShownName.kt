package app.flickwallet.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.flickwallet.model.AccountNames
import app.flickwallet.model.AppModel

@Composable
internal fun AppModel.observedNames(): AccountNames.Names {
    val names by accountNames.collectAsStateWithLifecycle()
    return names
}

@Composable
internal fun AppModel.shownName(id: Long, fallback: String): String = observedNames().of(id) ?: fallback
