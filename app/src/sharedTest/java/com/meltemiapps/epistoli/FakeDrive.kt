package com.meltemiapps.epistoli

import com.meltemiapps.epistoli.drive.*
import java.io.IOException

/** A pretend Google Drive with several people. It enforces the rules the design relies on: only the owner writes, others read only what is shared by link. */
class FakeDrive {
    class Item(val owner: String, val name: String, val parent: String?, val data: ByteArray?, val created: Double, var shared: Boolean = false, var key: String? = null)
    val items = linkedMapOf<String, Item>()
    var clock = 1_000_000.0
    val broken = mutableSetOf<String>()
    var downloads = 0
    private var next = 0

    fun account(owner: String) = object : DriveFiles {
        private fun mine(ref: DriveRef) = items[ref.id]?.takeIf { it.owner == owner } ?: throw DriveHttp.HttpException(404)
        private fun add(item: Item) = DriveRef("file-${1000 + next++}-id").also { items[it.id] = item }
        private fun readable(ref: DriveRef): Item {
            if (ref.id in broken) throw IOException("unreachable")
            val item = items[ref.id] ?: throw DriveHttp.HttpException(404)
            val folder = item.parent?.let { items[it] } ?: item
            if (!folder.shared || (item === folder && item.key != ref.key)) throw DriveHttp.HttpException(404)
            return item
        }
        private fun children(ref: DriveRef) = items.filter { it.value.parent == ref.id }.map { (id, i) -> DriveFile(DriveRef(id), i.name, i.data!!.size.toLong(), i.created) }

        override fun createFolder(name: String) = add(Item(owner, name, null, null, clock))
        override fun shareByLink(folder: DriveRef): DriveRef { val i = mine(folder); i.shared = true; i.key = "key${folder.id.filter { it.isDigit() }}"; return folder.copy(key = i.key) }
        override fun upload(folder: DriveRef, name: String, data: ByteArray) { mine(folder); clock += 1; add(Item(owner, name, folder.id, data, clock)) }
        override fun listOwn(folder: DriveRef): List<DriveFile> { mine(folder); return children(folder) }
        override fun delete(file: DriveRef) { mine(file); items -= file.id }
        override fun list(folder: DriveRef): List<DriveFile> { readable(folder); return children(folder) }
        override fun download(file: DriveRef, limit: Long): ByteArray? { downloads++; return readable(file).data!!.also { if (it.size > limit) throw IOException("too large") } }
    }
}
