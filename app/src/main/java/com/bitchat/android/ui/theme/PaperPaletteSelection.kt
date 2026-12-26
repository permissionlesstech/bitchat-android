package com.bitchat.android.ui.theme

/** Selects the palette for a brightness and [ChatUiMode] style pair. */
fun paperPaletteFor(darkTheme: Boolean, mode: ChatUiMode): PaperPalette = when (mode) {
    ChatUiMode.Paper -> if (darkTheme) DarkPaperPalette else LightPaperPalette
    ChatUiMode.Matrix -> if (darkTheme) DarkMatrixPalette else LightMatrixPalette
}
