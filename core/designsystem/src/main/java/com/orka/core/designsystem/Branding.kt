package com.orka.core.designsystem

import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource

/** Transparent artwork for dark backgrounds. Shown where ORKA introduces itself, not on every screen. */
@Composable
fun OrkaWordmark(modifier: Modifier = Modifier) {
    Image(painterResource(R.drawable.orka_wordmark), contentDescription = "ORKA", modifier = modifier, contentScale = ContentScale.Fit)
}
