/*
 * The glyph outlines in this file are from Lucide (https://lucide.dev), redrawn at a lighter stroke,
 * except where a glyph says otherwise.
 *
 * ISC License
 *
 * Copyright (c) 2026 Lucide Icons and Contributors
 *
 * Permission to use, copy, modify, and/or distribute this software for any purpose with or without
 * fee is hereby granted, provided that the above copyright notice and this permission notice appear
 * in all copies.
 *
 * THE SOFTWARE IS PROVIDED "AS IS" AND THE AUTHOR DISCLAIMS ALL WARRANTIES WITH REGARD TO THIS
 * SOFTWARE INCLUDING ALL IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS. IN NO EVENT SHALL THE
 * AUTHOR BE LIABLE FOR ANY SPECIAL, DIRECT, INDIRECT, OR CONSEQUENTIAL DAMAGES OR ANY DAMAGES
 * WHATSOEVER RESULTING FROM LOSS OF USE, DATA OR PROFITS, WHETHER IN AN ACTION OF CONTRACT,
 * NEGLIGENCE OR OTHER TORTIOUS ACTION, ARISING OUT OF OR IN CONNECTION WITH THE USE OR PERFORMANCE
 * OF THIS SOFTWARE.
 *
 * Some of the glyphs are derived from the Feather project, under the MIT License:
 *
 * Copyright (c) 2013-present Cole Bemis
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy of this software and
 * associated documentation files (the "Software"), to deal in the Software without restriction,
 * including without limitation the rights to use, copy, modify, merge, publish, distribute,
 * sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all copies or
 * substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT
 * NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND
 * NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM,
 * DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT
 * OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
 */
@file:Suppress("MaxLineLength")

package com.bitchat.android.core.ui.component.paper

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.vector.VectorGroup
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.unit.dp

/**
 * The app's one glyph family: open outlines on a 24 grid with a 1.5 stroke and round ends.
 *
 * That stroke is the same weight as the `ic_spec_*` drawables (1.25 on a 20 grid), so the two sets
 * mix freely in one list. Each glyph stands for one concept across the app; use these rather than
 * Material's `Icons`, whose heavier stroke and filled variants read as a second family. Solid
 * shapes are kept for state and playback: verified, favourite, bookmarked, play and pause.
 */
object PaperIcons {
    // Navigation and controls
    val ArrowLeft: ImageVector by line("ArrowLeft", autoMirror = true) {
        listOf(
            "m12 19-7-7 7-7",
            "M19 12H5",
        )
    }
    val ArrowRight: ImageVector by line("ArrowRight", autoMirror = true) {
        listOf(
            "M5 12h14",
            "m12 5 7 7-7 7",
        )
    }
    val ArrowUp: ImageVector by line("ArrowUp") {
        listOf(
            "m5 12 7-7 7 7",
            "M12 19V5",
        )
    }
    val ArrowDown: ImageVector by line("ArrowDown") {
        listOf(
            "M12 5v14",
            "m19 12-7 7-7-7",
        )
    }
    val ArrowUpDown: ImageVector by line("ArrowUpDown") {
        listOf(
            "m21 16-4 4-4-4",
            "M17 20V4",
            "m3 8 4-4 4 4",
            "M7 4v16",
        )
    }
    val ChevronRight: ImageVector by line("ChevronRight", autoMirror = true) {
        listOf(
            "m9 18 6-6-6-6",
        )
    }
    val ChevronDown: ImageVector by line("ChevronDown") {
        listOf(
            "m6 9 6 6 6-6",
        )
    }
    val ChevronsUpDown: ImageVector by line("ChevronsUpDown") {
        listOf(
            "m7 15 5 5 5-5",
            "m7 9 5-5 5 5",
        )
    }
    val Close: ImageVector by line("Close") {
        listOf(
            "M18 6 6 18",
            "m6 6 12 12",
        )
    }
    val Check: ImageVector by line("Check") {
        listOf(
            "M20 6 9 17l-5-5",
        )
    }
    val CheckCheck: ImageVector by line("CheckCheck") {
        listOf(
            "M18 6 7 17l-5-5",
            "m22 10-7.5 7.5L13 16",
        )
    }
    val CircleCheck: ImageVector by line("CircleCheck") {
        listOf(
            "M2 12a10 10 0 1 0 20 0a10 10 0 1 0 -20 0Z",
            "m16 9-5.5 5.5L8 12",
        )
    }
    val Plus: ImageVector by line("Plus") {
        listOf(
            "M5 12h14",
            "M12 5v14",
        )
    }
    val Minus: ImageVector by line("Minus") {
        listOf(
            "M5 12h14",
        )
    }
    val Search: ImageVector by line("Search") {
        listOf(
            "m21 21-4.34-4.34",
            "M3 11a8 8 0 1 0 16 0a8 8 0 1 0 -16 0Z",
        )
    }
    val SearchX: ImageVector by line("SearchX") {
        listOf(
            "m13.5 8.5-5 5",
            "m8.5 8.5 5 5",
            "M3 11a8 8 0 1 0 16 0a8 8 0 1 0 -16 0Z",
            "m21 21-4.3-4.3",
        )
    }
    val Ellipsis: ImageVector by line("Ellipsis") {
        listOf(
            "M11 12a1 1 0 1 0 2 0a1 1 0 1 0 -2 0Z",
            "M18 12a1 1 0 1 0 2 0a1 1 0 1 0 -2 0Z",
            "M4 12a1 1 0 1 0 2 0a1 1 0 1 0 -2 0Z",
        )
    }
    val EllipsisVertical: ImageVector by line("EllipsisVertical") {
        listOf(
            "M11 12a1 1 0 1 0 2 0a1 1 0 1 0 -2 0Z",
            "M11 5a1 1 0 1 0 2 0a1 1 0 1 0 -2 0Z",
            "M11 19a1 1 0 1 0 2 0a1 1 0 1 0 -2 0Z",
        )
    }
    val Star: ImageVector by line("Star") {
        listOf(
            "M11.525 2.295a.53.53 0 0 1 .95 0l2.31 4.679a2.123 2.123 0 0 0 1.595 1.16l5.166.756a.53.53 0 0 1 .294.904l-3.736 3.638a2.123 2.123 0 0 0-.611 1.878l.882 5.14a.53.53 0 0 1-.771.56l-4.618-2.428a2.122 2.122 0 0 0-1.973 0L6.396 21.01a.53.53 0 0 1-.77-.56l.881-5.139a2.122 2.122 0 0 0-.611-1.879L2.16 9.795a.53.53 0 0 1 .294-.906l5.165-.755a2.122 2.122 0 0 0 1.597-1.16Z",
        )
    }
    val Pencil: ImageVector by line("Pencil") {
        listOf(
            "M21.174 6.812a1 1 0 0 0-3.986-3.987L3.842 16.174a2 2 0 0 0-.5.83l-1.321 4.352a.5.5 0 0 0 .623.622l4.353-1.32a2 2 0 0 0 .83-.497Z",
            "m15 5 4 4",
        )
    }
    val Settings: ImageVector by line("Settings") {
        listOf(
            "M9.671 4.136a2.34 2.34 0 0 1 4.659 0 2.34 2.34 0 0 0 3.319 1.915 2.34 2.34 0 0 1 2.33 4.033 2.34 2.34 0 0 0 0 3.831 2.34 2.34 0 0 1-2.33 4.033 2.34 2.34 0 0 0-3.319 1.915 2.34 2.34 0 0 1-4.659 0 2.34 2.34 0 0 0-3.32-1.915 2.34 2.34 0 0 1-2.33-4.033 2.34 2.34 0 0 0 0-3.831A2.34 2.34 0 0 1 6.35 6.051a2.34 2.34 0 0 0 3.319-1.915",
            "M9 12a3 3 0 1 0 6 0a3 3 0 1 0 -6 0Z",
        )
    }
    val Info: ImageVector by line("Info") {
        listOf(
            "M2 12a10 10 0 1 0 20 0a10 10 0 1 0 -20 0Z",
            "M12 16v-4",
            "M12 8h.01",
        )
    }
    val CircleAlert: ImageVector by line("CircleAlert") {
        listOf(
            "M2 12a10 10 0 1 0 20 0a10 10 0 1 0 -20 0Z",
            "M12 8L12 12",
            "M12 16L12.01 16",
        )
    }
    val TriangleAlert: ImageVector by line("TriangleAlert") {
        listOf(
            "m21.73 18-8-14a2 2 0 0 0-3.48 0l-8 14A2 2 0 0 0 4 21h16a2 2 0 0 0 1.73-3",
            "M12 9v4",
            "M12 17h.01",
        )
    }
    val Circle: ImageVector by line("Circle") {
        listOf(
            "M2 12a10 10 0 1 0 20 0a10 10 0 1 0 -20 0Z",
        )
    }

    // Actions
    val Copy: ImageVector by line("Copy") {
        listOf(
            "M10 8h10a2 2 0 0 1 2 2v10a2 2 0 0 1 -2 2h-10a2 2 0 0 1 -2 -2v-10a2 2 0 0 1 2 -2Z",
            "M4 16c-1.1 0-2-.9-2-2V4c0-1.1.9-2 2-2h10c1.1 0 2 .9 2 2",
        )
    }
    val Trash: ImageVector by line("Trash") {
        listOf(
            "M10 11v6",
            "M14 11v6",
            "M19 6v14a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V6",
            "M3 6h18",
            "M8 6V4a2 2 0 0 1 2-2h4a2 2 0 0 1 2 2v2",
        )
    }
    val Download: ImageVector by line("Download") {
        listOf(
            "M12 15V3",
            "M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4",
            "m7 10 5 5 5-5",
        )
    }
    val CloudDownload: ImageVector by line("CloudDownload") {
        listOf(
            "M12 21v-8",
            "M5 16.748A7 7 0 1 1 15.71 9h1.79a4.5 4.5 0 0 1 1.5 8.742",
            "m9 18 3 3 3-3",
        )
    }
    val Share: ImageVector by line("Share") {
        listOf(
            "M15 5a3 3 0 1 0 6 0a3 3 0 1 0 -6 0Z",
            "M3 12a3 3 0 1 0 6 0a3 3 0 1 0 -6 0Z",
            "M15 19a3 3 0 1 0 6 0a3 3 0 1 0 -6 0Z",
            "M8.59 13.51L15.42 17.49",
            "M15.41 6.51L8.59 10.49",
        )
    }
    val RotateCw: ImageVector by line("RotateCw") {
        listOf(
            "M21 12a9 9 0 1 1-9-9c2.52 0 4.93 1 6.74 2.74L21 8",
            "M21 3v5h-5",
        )
    }
    val RotateCcw: ImageVector by line("RotateCcw") {
        listOf(
            "M3 12a9 9 0 1 0 9-9 9.75 9.75 0 0 0-6.74 2.74L3 8",
            "M3 3v5h5",
        )
    }
    val RefreshCw: ImageVector by line("RefreshCw") {
        listOf(
            "M3 12a9 9 0 0 1 9-9 9.75 9.75 0 0 1 6.74 2.74L21 8",
            "M21 3v5h-5",
            "M21 12a9 9 0 0 1-9 9 9.75 9.75 0 0 1-6.74-2.74L3 16",
            "M8 16H3v5",
        )
    }
    val Reply: ImageVector by line("Reply", autoMirror = true) {
        listOf(
            "M20 18v-2a4 4 0 0 0-4-4H4",
            "m9 17-5-5 5-5",
        )
    }
    val LogOut: ImageVector by line("LogOut", autoMirror = true) {
        listOf(
            "m16 17 5-5-5-5",
            "M21 12H9",
            "M9 21H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h4",
        )
    }
    val Link: ImageVector by line("Link") {
        listOf(
            "m11 6 1.5-1.5a5 5 0 0 1 8.415 3.51A5 5 0 0 1 19.5 11.5L18 13",
            "m13 18-1.5 1.5a5 5 0 0 1-8.415-3.51A5 5 0 0 1 4.5 12.5L6 11",
            "m9 15 6-6",
        )
    }
    val Megaphone: ImageVector by line("Megaphone") {
        listOf(
            "M11 6a13 13 0 0 0 8.4-2.8A1 1 0 0 1 21 4v12a1 1 0 0 1-1.6.8A13 13 0 0 0 11 14H5a2 2 0 0 1-2-2V8a2 2 0 0 1 2-2z",
            "M6 14a12 12 0 0 0 2.4 7.2 2 2 0 0 0 3.2-2.4A8 8 0 0 1 10 14",
            "M8 6v8",
        )
    }
    val Gamepad: ImageVector by line("Gamepad") {
        listOf(
            "M6 11h4",
            "M8 9v4",
            "M15 12h.01",
            "M18 10h.01",
            "M17.32 5H6.68a4 4 0 0 0-3.978 3.59c-.006.052-.01.101-.017.152C2.604 9.416 2 14.456 2 16a3 3 0 0 0 3 3c1 0 1.5-.5 2-1l1.414-1.414A2 2 0 0 1 9.828 16h4.344a2 2 0 0 1 1.414.586L17 18c.5.5 1 1 2 1a3 3 0 0 0 3-3c0-1.545-.604-6.584-.685-7.258-.007-.05-.011-.1-.017-.151A4 4 0 0 0 17.32 5z",
        )
    }
    val Ban: ImageVector by line("Ban") {
        listOf(
            "M2 12a10 10 0 1 0 20 0a10 10 0 1 0 -20 0Z",
            "M4.929 4.929 19.07 19.071",
        )
    }
    val Shuffle: ImageVector by line("Shuffle") {
        listOf(
            "m18 14 4 4-4 4",
            "m18 2 4 4-4 4",
            "M2 18h1.973a4 4 0 0 0 3.3-1.7l5.454-8.6a4 4 0 0 1 3.3-1.7H22",
            "M2 6h1.972a4 4 0 0 1 3.6 2.2",
            "M22 18h-6.041a4 4 0 0 1-3.3-1.8l-.359-.45",
        )
    }
    val Timer: ImageVector by line("Timer") {
        listOf(
            "M10 2L14 2",
            "M12 14L15 11",
            "M4 14a8 8 0 1 0 16 0a8 8 0 1 0 -16 0Z",
        )
    }
    val Clock: ImageVector by line("Clock") {
        listOf(
            "M2 12a10 10 0 1 0 20 0a10 10 0 1 0 -20 0Z",
            "M12 6v6l4 2",
        )
    }
    val Power: ImageVector by line("Power") {
        listOf(
            "M12 2v10",
            "M18.4 6.6a9 9 0 1 1-12.77.04",
        )
    }
    val Pointer: ImageVector by line("Pointer") {
        listOf(
            "M22 14a8 8 0 0 1-8 8",
            "M18 11v-1a2 2 0 0 0-2-2 2 2 0 0 0-2 2",
            "M14 10V9a2 2 0 0 0-2-2 2 2 0 0 0-2 2v1",
            "M10 9.5V4a2 2 0 0 0-2-2 2 2 0 0 0-2 2v10",
            "M18 11a2 2 0 1 1 4 0v3a8 8 0 0 1-8 8h-2c-2.8 0-4.5-.86-5.99-2.34l-3.6-3.6a2 2 0 0 1 2.83-2.82L7 15",
        )
    }
    val Pin: ImageVector by line("Pin") {
        listOf(
            "M12 17v5",
            "M9 10.76a2 2 0 0 1-1.11 1.79l-1.78.9A2 2 0 0 0 5 15.24V16a1 1 0 0 0 1 1h12a1 1 0 0 0 1-1v-.76a2 2 0 0 0-1.11-1.79l-1.78-.9A2 2 0 0 1 15 10.76V7a1 1 0 0 1 1-1 2 2 0 0 0 0-4H8a2 2 0 0 0 0 4 1 1 0 0 1 1 1z",
        )
    }
    val ZoomIn: ImageVector by line("ZoomIn") {
        listOf(
            "M3 11a8 8 0 1 0 16 0a8 8 0 1 0 -16 0Z",
            "M21 21L16.65 16.65",
            "M11 8L11 14",
            "M8 11L14 11",
        )
    }
    val Rotate3d: ImageVector by line("Rotate3d") {
        listOf(
            "m15.194 13.707 3.814 1.86-1.86 3.814",
            "M16.472 7.528A5 10 0 1 0 13 21.798",
            "M21.798 11A10 5 0 1 0 19 15.57",
        )
    }

    // People and conversations
    val User: ImageVector by line("User") {
        listOf(
            "M19 21v-2a4 4 0 0 0-4-4H9a4 4 0 0 0-4 4v2",
            "M8 7a4 4 0 1 0 8 0a4 4 0 1 0 -8 0Z",
        )
    }
    val Users: ImageVector by line("Users") {
        listOf(
            "M16 21v-2a4 4 0 0 0-4-4H6a4 4 0 0 0-4 4v2",
            "M16 3.128a4 4 0 0 1 0 7.744",
            "M22 21v-2a4 4 0 0 0-3-3.87",
            "M5 7a4 4 0 1 0 8 0a4 4 0 1 0 -8 0Z",
        )
    }
    val UserPlus: ImageVector by line("UserPlus") {
        listOf(
            "M16 21v-2a4 4 0 0 0-4-4H6a4 4 0 0 0-4 4v2",
            "M5 7a4 4 0 1 0 8 0a4 4 0 1 0 -8 0Z",
            "M19 8L19 14",
            "M22 11L16 11",
        )
    }
    val UserSearch: ImageVector by line("UserSearch") {
        listOf(
            "M6 7a4 4 0 1 0 8 0a4 4 0 1 0 -8 0Z",
            "M10.3 15H7a4 4 0 0 0-4 4v2",
            "M14 17a3 3 0 1 0 6 0a3 3 0 1 0 -6 0Z",
            "m21 21-1.9-1.9",
        )
    }
    val MessageCircle: ImageVector by line("MessageCircle") {
        listOf(
            "M2.992 16.342a2 2 0 0 1 .094 1.167l-1.065 3.29a1 1 0 0 0 1.236 1.168l3.413-.998a2 2 0 0 1 1.099.092 10 10 0 1 0-4.777-4.719",
        )
    }
    val MessagesSquare: ImageVector by line("MessagesSquare") {
        listOf(
            "M16 10a2 2 0 0 1-2 2H6.828a2 2 0 0 0-1.414.586l-2.202 2.202A.71.71 0 0 1 2 14.286V4a2 2 0 0 1 2-2h10a2 2 0 0 1 2 2z",
            "M20 9a2 2 0 0 1 2 2v10.286a.71.71 0 0 1-1.212.502l-2.202-2.202A2 2 0 0 0 17.172 19H10a2 2 0 0 1-2-2v-1",
        )
    }
    val Hash: ImageVector by line("Hash") {
        listOf(
            "M4 9L20 9",
            "M4 15L20 15",
            "M10 3L8 21",
            "M16 3L14 21",
        )
    }
    val Mail: ImageVector by line("Mail") {
        listOf(
            "m22 7-8.991 5.727a2 2 0 0 1-2.009 0L2 7",
            "M4 4h16a2 2 0 0 1 2 2v12a2 2 0 0 1 -2 2h-16a2 2 0 0 1 -2 -2v-12a2 2 0 0 1 2 -2Z",
        )
    }
    val MailOpen: ImageVector by line("MailOpen") {
        listOf(
            "M21.2 8.4c.5.38.8.97.8 1.6v10a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V10a2 2 0 0 1 .8-1.6l8-6a2 2 0 0 1 2.4 0z",
            "m22 10-8.97 5.7a1.94 1.94 0 0 1-2.06 0L2 10",
        )
    }
    val Bell: ImageVector by line("Bell") {
        listOf(
            "M10.268 21a2 2 0 0 0 3.464 0",
            "M3.262 15.326A1 1 0 0 0 4 17h16a1 1 0 0 0 .74-1.673C19.41 13.956 18 12.499 18 8A6 6 0 0 0 6 8c0 4.499-1.411 5.956-2.738 7.326",
        )
    }
    val BellOff: ImageVector by line("BellOff") {
        listOf(
            "M10.268 21a2 2 0 0 0 3.464 0",
            "M17 17H4a1 1 0 0 1-.74-1.673C4.59 13.956 6 12.499 6 8a6 6 0 0 1 .258-1.742",
            "m2 2 20 20",
            "M8.668 3.01A6 6 0 0 1 18 8c0 2.687.77 4.653 1.707 6.05",
        )
    }
    val Smile: ImageVector by line("Smile") {
        listOf(
            "M15 10V9",
            "M16.472 15a6 6 0 0 1-8.943 0",
            "M9 10V9",
            "M2 12a10 10 0 1 0 20 0a10 10 0 1 0 -20 0Z",
        )
    }
    val SmilePlus: ImageVector by line("SmilePlus") {
        listOf(
            "M13.267 2.08a10 10 0 1 0 8.653 8.653",
            "M15 10V9",
            "M16 5h6",
            "M16.472 15a6 6 0 0 1-8.943 0",
            "M19 2v6",
            "M9 10V9",
        )
    }

    // Mesh, radio and network
    /** Ours, not Lucide's: a phone in the middle, linked to the peers around it. */
    val Mesh: ImageVector by line("Mesh") {
        listOf(
            "M12 11V7.15",
            "M14.38 15.12 17.72 17.05",
            "M9.62 15.12 6.28 17.05",
            "M9.25 13.75a2.75 2.75 0 1 0 5.5 0a2.75 2.75 0 1 0 -5.5 0Z",
            "M10 5.15a2 2 0 1 0 4 0a2 2 0 1 0 -4 0Z",
            "M17.45 18.05a2 2 0 1 0 4 0a2 2 0 1 0 -4 0Z",
            "M2.55 18.05a2 2 0 1 0 4 0a2 2 0 1 0 -4 0Z",
        )
    }
    val Bluetooth: ImageVector by line("Bluetooth") {
        listOf(
            "m7 7 10 10-5 5V2l5 5L7 17",
        )
    }
    val BluetoothOff: ImageVector by line("BluetoothOff") {
        listOf(
            "m17 17-5 5V12l-5 5",
            "m2 2 20 20",
            "M14.5 9.5 17 7l-5-5v4.5",
        )
    }
    val BluetoothSearching: ImageVector by line("BluetoothSearching") {
        listOf(
            "m7 7 10 10-5 5V2l5 5L7 17",
            "M20.83 14.83a4 4 0 0 0 0-5.66",
            "M18 12h.01",
        )
    }
    val Wifi: ImageVector by line("Wifi") {
        listOf(
            "M12 20h.01",
            "M2 8.82a15 15 0 0 1 20 0",
            "M5 12.859a10 10 0 0 1 14 0",
            "M8.5 16.429a5 5 0 0 1 7 0",
        )
    }
    val Radio: ImageVector by line("Radio") {
        listOf(
            "M16.247 7.761a6 6 0 0 1 0 8.478",
            "M19.075 4.933a10 10 0 0 1 0 14.134",
            "M4.925 19.067a10 10 0 0 1 0-14.134",
            "M7.753 16.239a6 6 0 0 1 0-8.478",
            "M10 12a2 2 0 1 0 4 0a2 2 0 1 0 -4 0Z",
        )
    }
    val RadioTower: ImageVector by line("RadioTower") {
        listOf(
            "M4.9 16.1C1 12.2 1 5.8 4.9 1.9",
            "M7.8 4.7a6.14 6.14 0 0 0-.8 7.5",
            "M10 9a2 2 0 1 0 4 0a2 2 0 1 0 -4 0Z",
            "M16.2 4.8c2 2 2.26 5.11.8 7.47",
            "M19.1 1.9a9.96 9.96 0 0 1 0 14.1",
            "M9.5 18h5",
            "m8 22 4-11 4 11",
        )
    }
    val MonitorSmartphone: ImageVector by line("MonitorSmartphone") {
        listOf(
            "M10 14v4",
            "M18 5a2 2 0 0 0-2-2H4a2 2 0 0 0-2 2v7a2 2 0 0 0 2 2h7",
            "M7 18h4",
            "M17 9h3a2 2 0 0 1 2 2v8a2 2 0 0 1 -2 2h-3a2 2 0 0 1 -2 -2v-8a2 2 0 0 1 2 -2Z",
        )
    }
    val EthernetPort: ImageVector by line("EthernetPort") {
        listOf(
            "M10 8v1",
            "M14 8v1",
            "M18 8v1",
            "M19 17a2 2 0 0 0-1.765 1.059l-.47.882A2 2 0 0 1 15 20H9a2 2 0 0 1-1.765-1.059l-.47-.882A2 2 0 0 0 5 17H4a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2h16a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2z",
            "M6 8v1",
        )
    }
    val CloudOff: ImageVector by line("CloudOff") {
        listOf(
            "M10.94 5.274A7 7 0 0 1 15.71 10h1.79a4.5 4.5 0 0 1 4.222 6.057",
            "M18.796 18.81A4.5 4.5 0 0 1 17.5 19H9A7 7 0 0 1 5.79 5.78",
            "m2 2 20 20",
        )
    }
    val Globe: ImageVector by line("Globe") {
        listOf(
            "M2 12a10 10 0 1 0 20 0a10 10 0 1 0 -20 0Z",
            "M12 2a14.5 14.5 0 0 0 0 20 14.5 14.5 0 0 0 0-20",
            "M2 12h20",
        )
    }
    val Languages: ImageVector by line("Languages") {
        listOf(
            "m5 8 6 6",
            "m4 14 6-6 2-3",
            "M2 5h12",
            "M7 2h1",
            "m22 22-5-10-5 10",
            "M14 18h6",
        )
    }
    val Radar: ImageVector by line("Radar") {
        listOf(
            "M19.07 4.93A10 10 0 0 0 6.99 3.34",
            "M4 6h.01",
            "M2.29 9.62a10 10 0 1 0 19.02-1.27",
            "M16.24 7.76a6 6 0 1 0-8.01 8.91",
            "M12 18h.01",
            "M17.99 11.66a6 6 0 0 1-2.22 5.01",
            "M10 12a2 2 0 1 0 4 0a2 2 0 1 0 -4 0Z",
            "m13.41 10.59 5.66-5.66",
        )
    }

    // Place
    val Map: ImageVector by line("Map") {
        listOf(
            "M14.106 5.553a2 2 0 0 0 1.788 0l3.659-1.83A1 1 0 0 1 21 4.619v12.764a1 1 0 0 1-.553.894l-4.553 2.277a2 2 0 0 1-1.788 0l-4.212-2.106a2 2 0 0 0-1.788 0l-3.659 1.83A1 1 0 0 1 3 19.381V6.618a1 1 0 0 1 .553-.894l4.553-2.277a2 2 0 0 1 1.788 0z",
            "M15 5.764v15",
            "M9 3.236v15",
        )
    }
    val MapPin: ImageVector by line("MapPin") {
        listOf(
            "M20 10c0 4.993-5.539 10.193-7.399 11.799a1 1 0 0 1-1.202 0C9.539 20.193 4 14.993 4 10a8 8 0 0 1 16 0",
            "M9 10a3 3 0 1 0 6 0a3 3 0 1 0 -6 0Z",
        )
    }
    val MapPinOff: ImageVector by line("MapPinOff") {
        listOf(
            "M12.75 7.09a3 3 0 0 1 2.16 2.16",
            "M17.072 17.072c-1.634 2.17-3.527 3.912-4.471 4.727a1 1 0 0 1-1.202 0C9.539 20.193 4 14.993 4 10a8 8 0 0 1 1.432-4.568",
            "m2 2 20 20",
            "M8.475 2.818A8 8 0 0 1 20 10c0 1.183-.31 2.377-.81 3.533",
            "M9.13 9.13a3 3 0 0 0 3.74 3.74",
        )
    }
    val MapPinned: ImageVector by line("MapPinned") {
        listOf(
            "M18 8c0 3.613-3.869 7.429-5.393 8.795a1 1 0 0 1-1.214 0C9.87 15.429 6 11.613 6 8a6 6 0 0 1 12 0",
            "M4.474 15h-.197a1 1 0 0 0-.969.753l-1.097 4.35a1.5 1.5 0 0 0 1.444 1.898L20.344 22a1.5 1.5 0 0 0 1.446-1.897l-1.098-4.35a1 1 0 0 0-.969-.753h-.197",
            "M10 8a2 2 0 1 0 4 0a2 2 0 1 0 -4 0Z",
        )
    }
    val LocateFixed: ImageVector by line("LocateFixed") {
        listOf(
            "M2 12L5 12",
            "M19 12L22 12",
            "M12 2L12 5",
            "M12 19L12 22",
            "M5 12a7 7 0 1 0 14 0a7 7 0 1 0 -14 0Z",
            "M9 12a3 3 0 1 0 6 0a3 3 0 1 0 -6 0Z",
        )
    }
    val Compass: ImageVector by line("Compass") {
        listOf(
            "M2 12a10 10 0 1 0 20 0a10 10 0 1 0 -20 0Z",
            "m16.24 7.76-1.804 5.411a2 2 0 0 1-1.265 1.265L7.76 16.24l1.804-5.411a2 2 0 0 1 1.265-1.265z",
        )
    }
    val Layers: ImageVector by line("Layers") {
        listOf(
            "M12.83 2.18a2 2 0 0 0-1.66 0L2.6 6.08a1 1 0 0 0 0 1.83l8.58 3.91a2 2 0 0 0 1.66 0l8.58-3.9a1 1 0 0 0 0-1.83z",
            "M2 12a1 1 0 0 0 .58.91l8.6 3.91a2 2 0 0 0 1.65 0l8.58-3.9A1 1 0 0 0 22 12",
            "M2 17a1 1 0 0 0 .58.91l8.6 3.91a2 2 0 0 0 1.65 0l8.58-3.9A1 1 0 0 0 22 17",
        )
    }
    val Flame: ImageVector by line("Flame") {
        listOf(
            "M12 3q1 4 4 6.5t3 5.5a1 1 0 0 1-14 0 5 5 0 0 1 1-3 1 1 0 0 0 5 0c0-2-1.5-3-1.5-5q0-2 2.5-4",
        )
    }
    val Footprints: ImageVector by line("Footprints") {
        listOf(
            "M4 16v-2.38C4 11.5 2.97 10.5 3 8c.03-2.72 1.49-6 4.5-6C9.37 2 10 3.8 10 5.5c0 3.11-2 5.66-2 8.68V16a2 2 0 1 1-4 0",
            "M20 20v-2.38c0-2.12 1.03-3.12 1-5.62-.03-2.72-1.49-6-4.5-6C14.63 6 14 7.8 14 9.5c0 3.11 2 5.66 2 8.68V20a2 2 0 1 0 4 0",
            "M16 17h4",
            "M4 13h4",
        )
    }
    val Bookmark: ImageVector by line("Bookmark") {
        listOf(
            "M17 3a2 2 0 0 1 2 2v15a1 1 0 0 1-1.496.868l-4.512-2.578a2 2 0 0 0-1.984 0l-4.512 2.578A1 1 0 0 1 5 20V5a2 2 0 0 1 2-2z",
        )
    }

    // Trust and safety
    val ShieldCheck: ImageVector by line("ShieldCheck") {
        listOf(
            "M20 13c0 5-3.5 7.5-7.66 8.95a1 1 0 0 1-.67-.01C7.5 20.5 4 18 4 13V6a1 1 0 0 1 1-1c2 0 4.5-1.2 6.24-2.72a1.17 1.17 0 0 1 1.52 0C14.51 3.81 17 5 19 5a1 1 0 0 1 1 1z",
            "m9 12 2 2 4-4",
        )
    }
    val ShieldAlert: ImageVector by line("ShieldAlert") {
        listOf(
            "M20 13c0 5-3.5 7.5-7.66 8.95a1 1 0 0 1-.67-.01C7.5 20.5 4 18 4 13V6a1 1 0 0 1 1-1c2 0 4.5-1.2 6.24-2.72a1.17 1.17 0 0 1 1.52 0C14.51 3.81 17 5 19 5a1 1 0 0 1 1 1z",
            "M12 8v4",
            "M12 16h.01",
        )
    }
    val Siren: ImageVector by line("Siren") {
        listOf(
            "M7 18v-6a5 5 0 1 1 10 0v6",
            "M5 21a1 1 0 0 0 1 1h12a1 1 0 0 0 1-1v-1a2 2 0 0 0-2-2H7a2 2 0 0 0-2 2z",
            "M21 12h1",
            "M18.5 4.5 18 5",
            "M2 12h1",
            "M12 2v1",
            "m4.929 4.929.707.707",
            "M12 12v6",
        )
    }
    val LifeBuoy: ImageVector by line("LifeBuoy") {
        listOf(
            "M2 12a10 10 0 1 0 20 0a10 10 0 1 0 -20 0Z",
            "m4.93 4.93 4.24 4.24",
            "m14.83 9.17 4.24-4.24",
            "m14.83 14.83 4.24 4.24",
            "m9.17 14.83-4.24 4.24",
            "M8 12a4 4 0 1 0 8 0a4 4 0 1 0 -8 0Z",
        )
    }
    val Lock: ImageVector by line("Lock") {
        listOf(
            "M5 11h14a2 2 0 0 1 2 2v7a2 2 0 0 1 -2 2h-14a2 2 0 0 1 -2 -2v-7a2 2 0 0 1 2 -2Z",
            "M7 11V7a5 5 0 0 1 10 0v4",
        )
    }
    val LockOpen: ImageVector by line("LockOpen") {
        listOf(
            "M5 11h14a2 2 0 0 1 2 2v7a2 2 0 0 1 -2 2h-14a2 2 0 0 1 -2 -2v-7a2 2 0 0 1 2 -2Z",
            "M7 11V7a5 5 0 0 1 9.9-1",
        )
    }
    val EyeOff: ImageVector by line("EyeOff") {
        listOf(
            "M10.733 5.076a10.744 10.744 0 0 1 11.205 6.575 1 1 0 0 1 0 .696 10.8 10.8 0 0 1-1.444 2.49",
            "M14.084 14.158a3 3 0 0 1-4.242-4.242",
            "M17.479 17.499a10.75 10.75 0 0 1-15.417-5.151 1 1 0 0 1 0-.696 10.75 10.75 0 0 1 4.446-5.143",
            "m2 2 20 20",
        )
    }
    val Fingerprint: ImageVector by line("Fingerprint") {
        listOf(
            "M12 10a2 2 0 0 0-2 2c0 1.02-.1 2.51-.26 4",
            "M14 13.12c0 2.38 0 6.38-1 8.88",
            "M17.29 21.02c.12-.6.43-2.3.5-3.02",
            "M2 12a10 10 0 0 1 18-6",
            "M2 16h.01",
            "M21.8 16c.2-2 .131-5.354 0-6",
            "M5 19.5C5.5 18 6 15 6 12a6 6 0 0 1 .34-2",
            "M8.65 22c.21-.66.45-1.32.57-2",
            "M9 6.8a6 6 0 0 1 9 5.2v2",
        )
    }
    val BadgeCheck: ImageVector by line("BadgeCheck") {
        listOf(
            "M3.85 8.62a4 4 0 0 1 4.78-4.77 4 4 0 0 1 6.74 0 4 4 0 0 1 4.78 4.78 4 4 0 0 1 0 6.74 4 4 0 0 1-4.77 4.78 4 4 0 0 1-6.75 0 4 4 0 0 1-4.78-4.77 4 4 0 0 1 0-6.76",
            "m16 9-5.5 5.5L8 12",
        )
    }
    val QrCode: ImageVector by line("QrCode") {
        listOf(
            "M4 3h3a1 1 0 0 1 1 1v3a1 1 0 0 1 -1 1h-3a1 1 0 0 1 -1 -1v-3a1 1 0 0 1 1 -1Z",
            "M17 3h3a1 1 0 0 1 1 1v3a1 1 0 0 1 -1 1h-3a1 1 0 0 1 -1 -1v-3a1 1 0 0 1 1 -1Z",
            "M4 16h3a1 1 0 0 1 1 1v3a1 1 0 0 1 -1 1h-3a1 1 0 0 1 -1 -1v-3a1 1 0 0 1 1 -1Z",
            "M21 16h-3a2 2 0 0 0-2 2v3",
            "M21 21v.01",
            "M12 7v3a2 2 0 0 1-2 2H7",
            "M3 12h.01",
            "M12 3h.01",
            "M12 16v.01",
            "M16 12h1",
            "M21 12v.01",
            "M12 21v-1",
        )
    }
    val ScanQrCode: ImageVector by line("ScanQrCode") {
        listOf(
            "M17 12v4a1 1 0 0 1-1 1h-4",
            "M17 3h2a2 2 0 0 1 2 2v2",
            "M17 8V7",
            "M21 17v2a2 2 0 0 1-2 2h-2",
            "M3 7V5a2 2 0 0 1 2-2h2",
            "M7 17h.01",
            "M7 21H5a2 2 0 0 1-2-2v-2",
            "M8 7h3a1 1 0 0 1 1 1v3a1 1 0 0 1 -1 1h-3a1 1 0 0 1 -1 -1v-3a1 1 0 0 1 1 -1Z",
        )
    }

    // Media and files
    val Image: ImageVector by line("Image") {
        listOf(
            "M5 3h14a2 2 0 0 1 2 2v14a2 2 0 0 1 -2 2h-14a2 2 0 0 1 -2 -2v-14a2 2 0 0 1 2 -2Z",
            "M7 9a2 2 0 1 0 4 0a2 2 0 1 0 -4 0Z",
            "m21 15-3.086-3.086a2 2 0 0 0-2.828 0L6 21",
        )
    }
    val ImagePlus: ImageVector by line("ImagePlus") {
        listOf(
            "M16 5h6",
            "M19 2v6",
            "M21 11.5V19a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h7.5",
            "m21 15-3.086-3.086a2 2 0 0 0-2.828 0L6 21",
            "M7 9a2 2 0 1 0 4 0a2 2 0 1 0 -4 0Z",
        )
    }
    val ImageOff: ImageVector by line("ImageOff") {
        listOf(
            "M2 2L22 22",
            "M10.41 10.41a2 2 0 1 1-2.83-2.83",
            "M13.5 13.5L6 21",
            "M18 12L21 15",
            "M3.59 3.59A2 2 0 0 0 3 5v14a2 2 0 0 0 2 2h14c.55 0 1.052-.22 1.41-.59",
            "M21 15V5a2 2 0 0 0-2-2H9",
        )
    }
    val Camera: ImageVector by line("Camera") {
        listOf(
            "M13.997 4a2 2 0 0 1 1.76 1.05l.486.9A2 2 0 0 0 18.003 7H20a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V9a2 2 0 0 1 2-2h1.997a2 2 0 0 0 1.759-1.048l.489-.904A2 2 0 0 1 10.004 4z",
            "M9 13a3 3 0 1 0 6 0a3 3 0 1 0 -6 0Z",
        )
    }
    val SwitchCamera: ImageVector by line("SwitchCamera") {
        listOf(
            "M11 19H4a2 2 0 0 1-2-2V7a2 2 0 0 1 2-2h5",
            "M13 5h7a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2h-5",
            "M9 12a3 3 0 1 0 6 0a3 3 0 1 0 -6 0Z",
            "m18 22-3-3 3-3",
            "m6 2 3 3-3 3",
        )
    }
    val Video: ImageVector by line("Video") {
        listOf(
            "m16 13 5.223 3.482a.5.5 0 0 0 .777-.416V7.87a.5.5 0 0 0-.752-.432L16 10.5",
            "M4 6h10a2 2 0 0 1 2 2v8a2 2 0 0 1 -2 2h-10a2 2 0 0 1 -2 -2v-8a2 2 0 0 1 2 -2Z",
        )
    }
    val Keyboard: ImageVector by line("Keyboard") {
        listOf(
            "M4 4h16a2 2 0 0 1 2 2v12a2 2 0 0 1 -2 2h-16a2 2 0 0 1 -2 -2v-12a2 2 0 0 1 2 -2Z",
            "M10 8h.01",
            "M12 12h.01",
            "M14 8h.01",
            "M16 12h.01",
            "M18 8h.01",
            "M6 8h.01",
            "M7 16h10",
            "M8 12h.01",
        )
    }
    val Mic: ImageVector by line("Mic") {
        listOf(
            "M12 19v3",
            "M19 10v2a7 7 0 0 1-14 0v-2",
            "M12 2h0a3 3 0 0 1 3 3v7a3 3 0 0 1 -3 3h-0a3 3 0 0 1 -3 -3v-7a3 3 0 0 1 3 -3Z",
        )
    }
    val MicOff: ImageVector by line("MicOff") {
        listOf(
            "M12 19v3",
            "M15 9.34V5a3 3 0 0 0-5.68-1.33",
            "M16.95 16.95A7 7 0 0 1 5 12v-2",
            "M18.89 13.23A7 7 0 0 0 19 12v-2",
            "m2 2 20 20",
            "M9 9v3a3 3 0 0 0 5.12 2.12",
        )
    }
    val Volume: ImageVector by line("Volume") {
        listOf(
            "M11 4.702a.705.705 0 0 0-1.203-.498L6.413 7.587A1.4 1.4 0 0 1 5.416 8H3a1 1 0 0 0-1 1v6a1 1 0 0 0 1 1h2.416a1.4 1.4 0 0 1 .997.413l3.383 3.384A.705.705 0 0 0 11 19.298z",
            "M16 9a5 5 0 0 1 0 6",
            "M19.364 18.364a9 9 0 0 0 0-12.728",
        )
    }
    val VolumeOff: ImageVector by line("VolumeOff") {
        listOf(
            "M11 4.702a.705.705 0 0 0-1.203-.498L6.413 7.587A1.4 1.4 0 0 1 5.416 8H3a1 1 0 0 0-1 1v6a1 1 0 0 0 1 1h2.416a1.4 1.4 0 0 1 .997.413l3.383 3.384A.705.705 0 0 0 11 19.298z",
            "m22 9-6 6",
            "m16 9 6 6",
        )
    }
    val File: ImageVector by line("File") {
        listOf(
            "M6 22a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h8a2.4 2.4 0 0 1 1.704.706l3.588 3.588A2.4 2.4 0 0 1 20 8v12a2 2 0 0 1-2 2z",
            "M14 2v5a1 1 0 0 0 1 1h5",
        )
    }
    val Paperclip: ImageVector by line("Paperclip") {
        listOf(
            "m16 6-8.414 8.586a2 2 0 0 0 2.829 2.829l8.414-8.586a4 4 0 1 0-5.657-5.657l-8.379 8.551a6 6 0 1 0 8.485 8.485l8.379-8.551",
        )
    }

    // System
    val Battery: ImageVector by line("Battery") {
        listOf(
            "M22 14v-4",
            "M4 6h12a2 2 0 0 1 2 2v8a2 2 0 0 1 -2 2h-12a2 2 0 0 1 -2 -2v-8a2 2 0 0 1 2 -2Z",
        )
    }
    val Bug: ImageVector by line("Bug") {
        listOf(
            "M12 20v-9",
            "M14 7a4 4 0 0 1 4 4v3a6 6 0 0 1-12 0v-3a4 4 0 0 1 4-4z",
            "M14.12 3.88 16 2",
            "M21 21a4 4 0 0 0-3.81-4",
            "M21 5a4 4 0 0 1-3.55 3.97",
            "M22 13h-4",
            "M3 21a4 4 0 0 1 3.81-4",
            "M3 5a4 4 0 0 0 3.55 3.97",
            "M6 13H2",
            "m8 2 1.88 1.88",
            "M9 7.13V6a3 3 0 1 1 6 0v1.13",
        )
    }
    val Contrast: ImageVector by line("Contrast") {
        listOf(
            "M2 12a10 10 0 1 0 20 0a10 10 0 1 0 -20 0Z",
            "M12 18a6 6 0 0 0 0-12z",
        )
    }
    val Funnel: ImageVector by line("Funnel") {
        listOf(
            "M10 20a1 1 0 0 0 .553.895l2 1A1 1 0 0 0 14 21v-7a2 2 0 0 1 .517-1.341L21.74 4.67A1 1 0 0 0 21 3H3a1 1 0 0 0-.742 1.67l7.225 7.989A2 2 0 0 1 10 14z",
        )
    }
    val Gauge: ImageVector by line("Gauge") {
        listOf(
            "m12 14 4-4",
            "M3.34 19a10 10 0 1 1 17.32 0",
        )
    }
    val Palette: ImageVector by line("Palette") {
        listOf(
            "M12 22a1 1 0 0 1 0-20 10 9 0 0 1 10 9 5 5 0 0 1-5 5h-2.25a1.75 1.75 0 0 0-1.4 2.8l.3.4a1.75 1.75 0 0 1-1.4 2.8z",
            "M13 6.5a0.5 0.5 0 1 0 1 0a0.5 0.5 0 1 0 -1 0Z",
            "M17 10.5a0.5 0.5 0 1 0 1 0a0.5 0.5 0 1 0 -1 0Z",
            "M6 12.5a0.5 0.5 0 1 0 1 0a0.5 0.5 0 1 0 -1 0Z",
            "M8 7.5a0.5 0.5 0 1 0 1 0a0.5 0.5 0 1 0 -1 0Z",
        )
    }
    val Terminal: ImageVector by line("Terminal") {
        listOf(
            "M12 19h8",
            "m4 17 6-6-6-6",
        )
    }

    // Emoji categories
    val PersonStanding: ImageVector by line("PersonStanding") {
        listOf(
            "M12 8v6",
            "m16 21-.59-1.27A32.6 32.6 0 0 0 12 14a32.6 32.6 0 0 0-3.41 5.73L8 21",
            "M5 6s3.5 2 7 2 7-2 7-2",
            "M11 4a1 1 0 1 0 2 0a1 1 0 1 0 -2 0Z",
        )
    }
    val Leaf: ImageVector by line("Leaf") {
        listOf(
            "M11 20a10 10 0 0 0 10-10 25.9 25.9 0 0 0-1.04-7.281 1 1 0 0 0-1.755-.325C15.833 5.5 13 5.5 9.8 6.1A7 7 0 0 0 11 20",
            "M2 21a5 5 0 0 1 2.911-4.544C7.613 15.212 8.351 15.24 11 13",
        )
    }
    val Utensils: ImageVector by line("Utensils") {
        listOf(
            "M3 2v7c0 1.1.9 2 2 2h4a2 2 0 0 0 2-2V2",
            "M7 2v20",
            "M21 15V2a5 5 0 0 0-5 5v6c0 1.1.9 2 2 2zm0 0v7",
        )
    }
    val Trophy: ImageVector by line("Trophy") {
        listOf(
            "M10 14.66V17a1 1 0 0 1-1 1 2 2 0 0 0-2 2v2",
            "M14 14.66V17a1 1 0 0 0 1 1 2 2 0 0 1 2 2v2",
            "M17.916 10H19.5A2.5 2.5 0 0 0 22 7.5V5a1 1 0 0 0-1-1h-3",
            "M4 22h16",
            "M6 9a6 6 0 0 0 12 0V3a1 1 0 0 0-1-1H7a1 1 0 0 0-1 1z",
            "M6.084 10H4.5A2.5 2.5 0 0 1 2 7.5V5a1 1 0 0 1 1-1h3",
        )
    }
    val Car: ImageVector by line("Car") {
        listOf(
            "M19 17h2c.6 0 1-.4 1-1v-3c0-.9-.7-1.7-1.5-1.9C18.7 10.6 16 10 16 10s-1.3-1.4-2.2-2.3c-.5-.4-1.1-.7-1.8-.7H5c-.6 0-1.1.4-1.4.9l-1.4 2.9A3.7 3.7 0 0 0 2 12v4c0 .6.4 1 1 1h2",
            "M5 17a2 2 0 1 0 4 0a2 2 0 1 0 -4 0Z",
            "M9 17h6",
            "M15 17a2 2 0 1 0 4 0a2 2 0 1 0 -4 0Z",
        )
    }
    val Lightbulb: ImageVector by line("Lightbulb") {
        listOf(
            "M15 14c.2-1 .7-1.7 1.5-2.5 1-.9 1.5-2.2 1.5-3.5A6 6 0 0 0 6 8c0 1 .2 2.2 1.5 3.5.7.7 1.3 1.5 1.5 2.5",
            "M9 18h6",
            "M10 22h4",
        )
    }
    val Heart: ImageVector by line("Heart") {
        listOf(
            "M2 9.5a5.5 5.5 0 0 1 9.591-3.676.56.56 0 0 0 .818 0A5.49 5.49 0 0 1 22 9.5c0 2.29-1.5 4-3 5.5l-5.492 5.313a2 2 0 0 1-3 .019L5 15c-1.5-1.5-3-3.2-3-5.5",
        )
    }
    val Flag: ImageVector by line("Flag") {
        listOf(
            "M4 22V4a1 1 0 0 1 .4-.8A6 6 0 0 1 8 2c3 0 5 2 7.333 2q2 0 3.067-.8A1 1 0 0 1 20 4v10a1 1 0 0 1-.4.8A6 6 0 0 1 16 16c-3 0-5-2-8-2a6 6 0 0 0-4 1.528",
        )
    }

    private fun line(
        name: String,
        autoMirror: Boolean = false,
        paths: () -> List<String>,
    ): Lazy<ImageVector> = lazy(LazyThreadSafetyMode.PUBLICATION) {
        ImageVector.Builder(
            name = "PaperIcons.$name",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = GRID,
            viewportHeight = GRID,
            autoMirror = autoMirror,
        ).apply {
            paths().forEach { data ->
                addPath(
                    pathData = PathParser().parsePathString(data).toNodes(),
                    stroke = SolidColor(Color.Black),
                    strokeLineWidth = STROKE,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round,
                )
            }
        }.build()
    }

    private const val GRID = 24f
    private const val STROKE = 1.5f
}

/**
 * The same outline with its stroke scaled by [factor]. A glyph's stroke grows with its size, so a
 * large one drawn at list weight looks heavy beside the text; heroes and empty states use a lighter
 * cut. Solid shapes are unaffected.
 */
fun ImageVector.withStrokeScale(factor: Float): ImageVector =
    ImageVector.Builder(
        name = "$name@$factor",
        defaultWidth = defaultWidth,
        defaultHeight = defaultHeight,
        viewportWidth = viewportWidth,
        viewportHeight = viewportHeight,
        tintColor = tintColor,
        tintBlendMode = tintBlendMode,
        autoMirror = autoMirror,
    ).apply { addScaled(root, factor) }.build()

private fun ImageVector.Builder.addScaled(group: VectorGroup, factor: Float) {
    addGroup(
        name = group.name,
        rotate = group.rotation,
        pivotX = group.pivotX,
        pivotY = group.pivotY,
        scaleX = group.scaleX,
        scaleY = group.scaleY,
        translationX = group.translationX,
        translationY = group.translationY,
        clipPathData = group.clipPathData,
    )
    for (node in group) {
        when (node) {
            is VectorGroup -> addScaled(node, factor)
            is VectorPath -> addPath(
                pathData = node.pathData,
                pathFillType = node.pathFillType,
                name = node.name,
                fill = node.fill,
                fillAlpha = node.fillAlpha,
                stroke = node.stroke,
                strokeAlpha = node.strokeAlpha,
                strokeLineWidth = node.strokeLineWidth * factor,
                strokeLineCap = node.strokeLineCap,
                strokeLineJoin = node.strokeLineJoin,
                strokeLineMiter = node.strokeLineMiter,
                trimPathStart = node.trimPathStart,
                trimPathEnd = node.trimPathEnd,
                trimPathOffset = node.trimPathOffset,
            )
        }
    }
    clearGroup()
}
