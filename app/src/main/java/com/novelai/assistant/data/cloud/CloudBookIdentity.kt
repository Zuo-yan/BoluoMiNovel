package com.novelai.assistant.data.cloud

import java.nio.ByteBuffer
import java.security.MessageDigest

internal fun cloudFileId(originalChapters: Sequence<String>): String? {
    val digest = MessageDigest.getInstance("SHA-256")
    val length = ByteBuffer.allocate(Int.SIZE_BYTES)
    var count = 0
    originalChapters.forEach { chapter ->
        val bytes = chapter.replace("\r\n", "\n").replace('\r', '\n').toByteArray(Charsets.UTF_8)
        length.putInt(0, bytes.size)
        digest.update(length.array())
        digest.update(bytes)
        count++
    }
    return if (count == 0) null else "file:" + digest.digest().joinToString("") { "%02x".format(it) }
}

internal fun cloudOriginalChapterId(bookId: String, index: Int): String = "$bookId:original:$index"
