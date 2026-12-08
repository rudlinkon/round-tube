package com.roundtube

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.ZipInputStream

/**
 * Reads what Google Takeout (takeout.google.com) exports of a YouTube account.
 * This is the way to bring the account's subscriptions in without a login.
 */
object Takeout {
    /** A list of subscriptions is a few kilobytes. What is past this size is not read. */
    private const val MAX_BYTES = 4 * 1024 * 1024
    private val CHANNEL_ID = Regex("UC[0-9A-Za-z_-]{22}")

    /** How many channels are asked for their picture at the same time. */
    private const val PICTURE_REQUESTS = 4
    private val scope = MainScope()
    private var pictures: Job? = null

    /** The channels in the file at [uri]: a `subscriptions.csv`, or the zip that Takeout packs it in. Blocking. */
    fun subscriptions(context: Context, uri: Uri): List<Channel> =
        context.contentResolver.openInputStream(uri)?.use { subscriptions(BufferedInputStream(it)) } ?: emptyList()

    private fun subscriptions(file: BufferedInputStream): List<Channel> {
        file.mark(2)
        val isZip = file.read() == 'P'.code && file.read() == 'K'.code
        file.reset()
        if (!isZip) return parse(file.text())
        val zip = ZipInputStream(file)
        // Takeout names the folders and the file in the account's language, so every list in the zip is tried.
        return generateSequence { zip.nextEntry }
            .filter { !it.isDirectory && it.name.endsWith(".csv", ignoreCase = true) }
            .map { parse(zip.text()) }
            .firstOrNull { it.isNotEmpty() } ?: emptyList()
    }

    /** One channel per line: its id, its address, its name. Other lines, such as the one naming the columns, are left out. */
    fun parse(csv: String): List<Channel> = csv.removePrefix("﻿").lineSequence().mapNotNull { line ->
        val fields = line.trim().split(",", limit = 3)
        val id = fields[0].takeIf(CHANNEL_ID::matches) ?: return@mapNotNull null
        val name = fields.getOrElse(2) { "" }.trim().let {
            // A name with a comma in it is in quotes, with its own quotes doubled.
            if (it.length >= 2 && it.startsWith('"') && it.endsWith('"')) it.substring(1, it.length - 1).replace("\"\"", "\"") else it
        }
        Channel("https://www.youtube.com/channel/$id", name, null)
    }.distinctBy { it.url }.toList()

    /**
     * The export names the channels and no more. This fetches, for every subscribed channel without
     * a picture, its picture and its name as it is now. It stops when the connection is gone, and
     * goes on from there the next time it is called.
     */
    fun fetchPictures() {
        if (pictures?.isActive == true) return
        pictures = scope.launch {
            // Channels YouTube gave no picture for, such as closed ones, are asked once.
            val asked = HashSet<String>()
            while (Net.online) {
                val channels = Store.subscriptions.filter { it.thumbnail == null && it.url !in asked }.take(PICTURE_REQUESTS)
                if (channels.isEmpty()) return@launch
                val found = channels.map { async(Dispatchers.IO) { runCatching { YouTube.channelInfo(it.url) } } }.awaitAll()
                channels.zip(found).forEach { (channel, result) ->
                    if (result.exceptionOrNull()?.isOffline() == true) return@launch
                    asked += channel.url
                    result.onSuccess { Store.updateSubscription(channel.url, it) }
                }
            }
        }
    }

    private fun InputStream.text(): String {
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (bytes.size() < MAX_BYTES) {
            val count = read(buffer)
            if (count < 0) break
            bytes.write(buffer, 0, count)
        }
        return bytes.toString("UTF-8")
    }
}
