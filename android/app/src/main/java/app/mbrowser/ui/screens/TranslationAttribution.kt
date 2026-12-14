package app.mbrowser.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.mbrowser.R

@Composable
internal fun GoogleTranslationAttribution(modifier: Modifier = Modifier) {
    Image(
        painterResource(R.drawable.translation_google),
        contentDescription = stringResource(R.string.tr_google_attribution),
        modifier = modifier.background(Color.White).padding(horizontal = 4.dp, vertical = 2.dp).height(20.dp),
    )
}
