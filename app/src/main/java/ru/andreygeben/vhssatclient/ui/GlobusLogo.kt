package ru.andreygeben.vhssatclient.ui

import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import ru.andreygeben.vhssatclient.R

internal const val GLOBUS_LOGO_ASPECT = 425f / 240f

/** Compact dark-theme wordmark used by the mosaic header and the sources screen. */
@Composable
internal fun GlobusLogo(modifier: Modifier = Modifier) {
    Image(
        painter = painterResource(R.drawable.globus_tv_logo),
        contentDescription = "Globus-TV",
        modifier = modifier
    )
}
