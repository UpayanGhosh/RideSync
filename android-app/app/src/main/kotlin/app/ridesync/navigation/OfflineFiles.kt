package app.ridesync.navigation

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

object OfflineFiles {
    private const val MAX_FILE_BYTES=4L*1024*1024*1024
    fun root(context: Context)=File(context.filesDir,"offline-navigation").apply { mkdirs() }
    fun map(context: Context)=File(root(context),"region.map")
    fun segments(context: Context)=File(root(context),"segments4").apply { mkdirs() }
    fun profile(context: Context): File {
        val folder=File(root(context),"profiles2").apply { mkdirs() }
        listOf("motorcycle.brf","lookups.dat").forEach { name ->
            val bytes=context.assets.open("routing/$name").use { it.readBytes() }
            val target=File(folder,name)
            if(!target.exists() || !target.readBytes().contentEquals(bytes)) target.writeBytes(bytes)
        }
        return File(folder,"motorcycle.brf")
    }
    fun summary(context: Context): String {
        val count=segments(context).listFiles()?.count { it.extension=="rd5" } ?: 0
        return "${if(map(context).isFile) "Map imported" else "No offline map"} · $count routing regions"
    }
    private fun displayName(context: Context,uri: Uri)=context.contentResolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use { cursor ->
            if(cursor.moveToFirst()) cursor.getString(0) else null
        } ?: error("Could not read the selected file name")
    fun importDocuments(context: Context,uris: List<Uri>) {
        require(uris.count { displayName(context,it).endsWith(".map",true) }<=1) { "Select one map covering the route, plus any required .rd5 files" }
        uris.forEach { importDocument(context,it) }
    }
    fun importDocument(context: Context,uri: Uri) {
        val name=displayName(context,uri)
        val target=when {
            name.endsWith(".map",true) -> map(context)
            Regex("[EW]\\d{1,3}_[NS]\\d{1,2}\\.rd5").matches(name) -> File(segments(context),name)
            else -> error("Select a Mapsforge .map file or BRouter regional .rd5 files")
        }
        val temporary=File.createTempFile("import-",".tmp",target.parentFile)
        try {
            context.contentResolver.openInputStream(uri)?.use { input -> temporary.outputStream().use { output ->
                val buffer=ByteArray(65_536);var total=0L
                while(true) {
                    val count=input.read(buffer);if(count<0) break
                    total+=count;require(total<=MAX_FILE_BYTES) { "Offline file exceeds 4 GiB" }
                    output.write(buffer,0,count)
                }
            } } ?: error("Could not open the selected file")
            if(target.extension=="map") {
                val magic=temporary.inputStream().use { input -> ByteArray(20).also { require(input.read(it)==20) { "Invalid map file" } } }
                require(magic.toString(Charsets.US_ASCII)=="mapsforge binary OSM") { "This is not a Mapsforge map file" }
            } else require(temporary.length()>=64) { "Routing file is incomplete" }
            Files.move(temporary.toPath(),target.toPath(),StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE)
        } finally { temporary.delete() }
    }
}
