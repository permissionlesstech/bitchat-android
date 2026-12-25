package com.bitchat.watch.ui

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())

internal fun formatTime(date: Date): String = timeFormat.format(date)
