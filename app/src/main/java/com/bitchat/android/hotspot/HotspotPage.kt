package com.bitchat.android.hotspot

import android.content.Context
import android.text.TextUtils
import androidx.annotation.StringRes
import com.bitchat.android.R
import com.bitchat.android.core.ui.icon.BITCHAT_MARK_PATH_DATA

// Drawings from PaperIcons. The mark comes from BitChatIcon.
private const val DOWNLOAD = "M12 15V3M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4M7 10l5 5 5-5"
private const val FILE = "M6 22a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h8a2.4 2.4 0 0 1 1.704.706l3.588 3.588" +
    "A2.4 2.4 0 0 1 20 8v12a2 2 0 0 1-2 2zM14 2v5a1 1 0 0 0 1 1h5"
private const val SHIELD_CHECK = "M20 13c0 5-3.5 7.5-7.66 8.95a1 1 0 0 1-.67-.01C7.5 20.5 4 18 4 13V6a1 1 0 0 1 1-1" +
    "c2 0 4.5-1.2 6.24-2.72a1.17 1.17 0 0 1 1.52 0C14.51 3.81 17 5 19 5a1 1 0 0 1 1 1zM9 12l2 2 4-4"
private const val PHONE = "M8 2h8a2 2 0 0 1 2 2v16a2 2 0 0 1-2 2H8a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2zM11 18h2"

/**
 * The page a visitor downloads the app from, in the app's own look (docs/soft-paper-design.md).
 *
 * The visitor has no internet, so the page asks for nothing but [apkPath] and [fontPath]. Their
 * browser may be as old as their phone, so the CSS keeps to what Android 8 came with.
 *
 * @param texts the app's context in [language]
 * @param version the version offered, or null if it can't be read
 */
internal fun hotspotPageHtml(
    texts: Context,
    language: String,
    version: String?,
    apkSizeMb: Long,
    apkPath: String,
    fontPath: String,
): String {
    fun text(@StringRes id: Int, vararg arguments: Any) = TextUtils.htmlEncode(texts.getString(id, *arguments))
    fun icon(path: String) = """<svg class="icon" viewBox="0 0 24 24" aria-hidden="true"><path d="$path"/></svg>"""
    fun step(path: String, @StringRes title: Int, @StringRes body: Int) =
        """<li>${icon(path)}<div><h3>${text(title)}</h3><p>${text(body)}</p></div></li>"""

    val direction = if (HotspotPageLanguages.isRightToLeft(language)) "rtl" else "ltr"
    val versionChip = version?.let {
        """<span class="label version"><bdi>${text(R.string.version_prefix, it)}</bdi></span>"""
    }.orEmpty()

    return """
<!DOCTYPE html>
<html lang="$language" dir="$direction">
<head>
    <meta charset="UTF-8">
    <meta name="viewport" content="width=device-width, initial-scale=1">
    <meta name="color-scheme" content="light dark">
    <meta name="theme-color" content="#F4F2EE" media="(prefers-color-scheme: light)">
    <meta name="theme-color" content="#121110" media="(prefers-color-scheme: dark)">
    <title>${text(R.string.hotspot_page_download)}</title>
    <style>
        @font-face {
            font-family: "Geist Mono";
            src: url("$fontPath") format("truetype");
            font-weight: 500;
            font-display: swap;
        }

        :root {
            --paper: #F4F2EE;
            --card: #FFFFFF;
            --sunken: #EBE7DF;
            --hairline: #E2DED6;
            --ink: #141414;
            --on-ink: #F4F2EE;
            --ink-muted: #5C5850;
            --ink-faint: #6B6760;
            --green: #2F7A45;
            --card-edge: 0 10px 28px -8px rgba(80, 66, 40, .16), 0 1px 2px rgba(80, 66, 40, .05);
            --label-spacing: .08em;
        }

        @media (prefers-color-scheme: dark) {
            :root {
                --paper: #121110;
                --card: #1D1C1A;
                --sunken: #282623;
                --hairline: #2E2B28;
                --ink: #F2EFEA;
                --on-ink: #141414;
                --ink-muted: #B5B0A8;
                --ink-faint: #969188;
                --green: #7DC493;
                --card-edge: inset 0 0 0 1px #2E2B28;
            }
        }

        /* Letter spacing breaks the joins of these scripts. */
        :root:lang(ar), :root:lang(fa), :root:lang(ur), :root:lang(pa),
        :root:lang(hi), :root:lang(ne), :root:lang(bn) {
            --label-spacing: 0;
        }

        * {
            margin: 0;
            padding: 0;
            box-sizing: border-box;
        }

        body {
            font: 16px/1.45 Roboto, -apple-system, BlinkMacSystemFont, "Segoe UI", sans-serif;
            background: var(--paper);
            color: var(--ink);
            overflow-wrap: break-word;
            -webkit-text-size-adjust: 100%;
        }

        /* Korean breaks lines between words. */
        body:lang(ko) {
            word-break: keep-all;
        }

        main {
            max-width: 472px;
            margin: 0 auto;
            padding: 24px 16px 32px;
        }

        .card {
            background: var(--card);
            border-radius: 22px;
            box-shadow: var(--card-edge);
        }

        .label {
            font: 500 11px/1.5 "Geist Mono", monospace;
            letter-spacing: var(--label-spacing);
            text-transform: uppercase;
            color: var(--ink-faint);
        }

        /* Many phones have no font with Georgian capitals. */
        .label:lang(ka) {
            text-transform: none;
        }

        .icon {
            width: 22px;
            height: 22px;
            fill: none;
            stroke: currentColor;
            stroke-width: 1.5;
            stroke-linecap: round;
            stroke-linejoin: round;
        }

        .app {
            padding: 20px;
        }

        .identity {
            display: grid;
            grid-template-columns: 68px 1fr auto;
            align-items: center;
        }

        .mark {
            grid-row: 1 / 3;
            width: 52px;
            height: 52px;
            fill: currentColor;
        }

        h1 {
            font-size: 28px;
            line-height: 1.15;
            letter-spacing: -.03em;
        }

        .version {
            padding: 3px 8px;
            border-radius: 99px;
            background: var(--sunken);
            color: var(--ink-muted);
            text-transform: none;
        }

        .tagline {
            grid-column: 2 / 4;
            font-size: 14px;
            color: var(--ink-muted);
        }

        .download {
            display: grid;
            grid-template-columns: auto auto;
            justify-content: center;
            align-items: center;
            min-height: 52px;
            margin: 20px 0 12px;
            padding: 12px 16px;
            border-radius: 26px;
            background: var(--ink);
            color: var(--on-ink);
            font-weight: 600;
            text-decoration: none;
            -webkit-tap-highlight-color: transparent;
            transition: transform .15s;
        }

        .download span {
            -webkit-margin-start: 10px;
            margin-inline-start: 10px;
        }

        .download:active {
            transform: scale(.98);
        }

        .download:focus-visible {
            outline: 2px solid var(--green);
            outline-offset: 3px;
        }

        .facts, footer {
            text-align: center;
            text-wrap: balance;
        }

        h2.label {
            margin: 28px 16px 8px;
        }

        ol {
            list-style: none;
        }

        li {
            display: grid;
            grid-template-columns: 54px 1fr;
        }

        li .icon {
            margin: 14px 16px;
        }

        li div {
            padding: 14px 0;
            -webkit-padding-end: 16px;
            padding-inline-end: 16px;
        }

        li + li div {
            border-top: 1px solid var(--hairline);
        }

        h3 {
            font-size: 15px;
            font-weight: 600;
        }

        li p, .note {
            font-size: 14px;
            line-height: 1.4;
            color: var(--ink-muted);
        }

        .note {
            margin: 20px 0 28px;
            padding: 12px 16px;
            border-radius: 16px;
            background: var(--sunken);
        }

        .note strong {
            font-weight: 600;
            color: var(--ink);
        }
    </style>
</head>
<body>
    <main>
        <section class="card app">
            <div class="identity">
                <svg class="mark" viewBox="0 0 14 13" aria-hidden="true"><path fill-rule="evenodd" d="$BITCHAT_MARK_PATH_DATA"/></svg>
                <h1>bitchat</h1>
                $versionChip
                <p class="tagline">${text(R.string.about_tagline)}</p>
            </div>
            <a class="download" href="$apkPath">${icon(DOWNLOAD)}<span>${text(R.string.hotspot_page_download)}</span></a>
            <p class="label facts"><bdi>${text(R.string.hotspot_page_size_mb, apkSizeMb)}</bdi> · ${text(R.string.hotspot_page_offline)}</p>
        </section>

        <h2 class="label">${text(R.string.hotspot_page_steps_title)}</h2>
        <ol class="card" role="list">
            ${step(FILE, R.string.hotspot_page_step_1_title, R.string.hotspot_page_step_1_body)}
            ${step(SHIELD_CHECK, R.string.hotspot_page_step_2_title, R.string.hotspot_page_step_2_body)}
            ${step(PHONE, R.string.hotspot_page_step_3_title, R.string.hotspot_page_step_3_body)}
        </ol>

        <p class="note"><strong>${text(R.string.hotspot_page_note_title)}</strong> ${text(R.string.hotspot_page_note_body)}</p>

        <footer class="label">${text(R.string.about_footer)}</footer>
    </main>
</body>
</html>
    """.trim()
}
