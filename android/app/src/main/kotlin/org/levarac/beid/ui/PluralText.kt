package org.levarac.beid.ui

import android.content.Context
import android.content.res.Configuration
import androidx.annotation.PluralsRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import org.levarac.beid.R
import java.util.Locale

/**
 * A text with a count, in the plural form of the language that the text is
 * written in. Android itself picks the form by the language of the phone. On a
 * phone in Japanese, which has one form, that gives "1 records". The digits
 * stay those of the phone.
 */
fun Context.pluralText(@PluralsRes id: Int, count: Int, vararg arguments: Any): String {
    val language = Configuration(resources.configuration)
    language.setLocale(Locale.forLanguageTag(getString(R.string.text_language)))
    val text = createConfigurationContext(language).resources.getQuantityText(id, count).toString()
    return String.format(resources.configuration.locales[0], text, *arguments)
}

@Composable
fun pluralText(@PluralsRes id: Int, count: Int, vararg arguments: Any): String =
    LocalContext.current.pluralText(id, count, *arguments)
