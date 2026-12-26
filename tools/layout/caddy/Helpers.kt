package app.lawnchair.util

import android.content.Context

infix fun Int.hasFlag(flag: Int) = this and flag != 0
fun <T> ensureOnMainThread(block: (Context) -> T) = block
fun <T> useApplicationContext(block: (Context) -> T) = block
fun String.toTitleCase() = split(' ').joinToString(" ") { it.replaceFirstChar(Char::uppercase) }
fun <T : Any> listWhileNotNull(block: () -> T?): List<T> = generateSequence(block).toList()
