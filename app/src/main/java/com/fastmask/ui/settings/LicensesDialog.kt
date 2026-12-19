package com.fastmask.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.fastmask.R
import com.fastmask.ui.adaptive.HingeAwareAlertDialog
import com.fastmask.ui.components.DialogTextButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private class BundledLicense(
    val component: String,
    val license: String,
    val rawRes: Int,
)

// Proper names are not translated; the license texts are legal text and ship verbatim.
private val bundledLicenses =
    listOf(
        BundledLicense("Google Sans Flex (font)", "SIL Open Font License 1.1", R.raw.google_sans_flex_ofl),
        BundledLicense("Material Symbols \"alternate_email\" (launcher icon)", "Apache License 2.0", R.raw.apache_2_0),
    )

private val PARAGRAPH_JOIN_REGEX = Regex("(?<=\\S)[ \\t]*\\r?\\n[ \\t]*(?=\\S)")
private val HORIZONTAL_RULE_REGEX = Regex("-{5,}")

/** The license files are hard-wrapped at about 80 columns, which leaves ragged half-lines in a narrower dialog. */
private fun reflow(text: String): String =
    text
        .replace(PARAGRAPH_JOIN_REGEX, " ")
        .replace(HORIZONTAL_RULE_REGEX, "———")

/** Both licenses (SIL OFL 1.1 font, Apache 2.0 icon glyph) require their text to accompany the software. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun LicensesDialog(onDismiss: () -> Unit) {
    val resources = LocalContext.current.resources
    val texts by produceState<List<String>?>(initialValue = null, resources) {
        value =
            withContext(Dispatchers.IO) {
                bundledLicenses.map { license ->
                    reflow(resources.openRawResource(license.rawRes).bufferedReader().use { it.readText() })
                }
            }
    }
    HingeAwareAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_licenses_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                bundledLicenses.forEachIndexed { index, license ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(license.component, style = MaterialTheme.typography.titleSmall)
                        Text(
                            license.license,
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        val body = texts?.getOrNull(index)
                        val motion = MaterialTheme.motionScheme
                        AnimatedVisibility(
                            visible = body != null,
                            enter = expandVertically(motion.defaultSpatialSpec()) + fadeIn(motion.defaultEffectsSpec()),
                        ) {
                            body?.let { text ->
                                Text(
                                    text,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = 8.dp),
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            DialogTextButton(text = stringResource(R.string.action_close), onClick = onDismiss)
        },
    )
}
