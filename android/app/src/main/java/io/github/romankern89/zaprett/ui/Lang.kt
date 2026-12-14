package io.github.romankern89.zaprett.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import io.github.romankern89.zaprett.R

/**
 * Language of the texts that come with the data (services, strategies): ru, zh or en. Taken from the
 * resources, so it always matches the language Android picked for the interface.
 */
@Composable
fun lang(): String = stringResource(R.string.data_lang)
