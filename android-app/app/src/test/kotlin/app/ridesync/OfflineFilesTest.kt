package app.ridesync

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import app.ridesync.navigation.OfflineFiles
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35],application=Application::class)
class OfflineFilesTest {
    private val context get()=RuntimeEnvironment.getApplication()
    private fun document(name: String,bytes: ByteArray): Uri {
        val file=File.createTempFile("document-",".bin",context.cacheDir).apply { writeBytes(bytes) }
        val provider=object:ContentProvider() {
            override fun onCreate()=true
            override fun query(uri:Uri,projection:Array<out String>?,selection:String?,args:Array<out String>?,order:String?):Cursor = MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply { addRow(arrayOf(name)) }
            override fun getType(uri:Uri)="application/octet-stream"
            override fun openFile(uri:Uri,mode:String)=ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_READ_ONLY)
            override fun insert(uri:Uri,values:ContentValues?):Uri?=null
            override fun update(uri:Uri,values:ContentValues?,selection:String?,args:Array<out String>?)=0
            override fun delete(uri:Uri,selection:String?,args:Array<out String>?)=0
        }
        provider.attachInfo(context,ProviderInfo().apply { authority="offline-fixture" })
        ShadowContentResolver.registerProviderInternal("offline-fixture",provider)
        return Uri.parse("content://offline-fixture/selected")
    }

    @Test fun importsThroughContentResolverIntoOwnedStorage() {
        val map="mapsforge binary OSM".toByteArray()+ByteArray(100)
        OfflineFiles.importDocument(context,document("region.map",map))
        assertArrayEquals(map,OfflineFiles.map(context).readBytes())
        val segment=ByteArray(128) { it.toByte() }
        OfflineFiles.importDocument(context,document("E85_N20.rd5",segment))
        assertArrayEquals(segment,File(OfflineFiles.segments(context),"E85_N20.rd5").readBytes())
        assertTrue(OfflineFiles.summary(context).contains("1 routing regions"))
        assertTrue(OfflineFiles.profile(context).isFile)
    }

    @Test fun invalidReplacementPreservesExistingMapAndRejectsTraversal() {
        val valid="mapsforge binary OSM".toByteArray()+ByteArray(100)
        OfflineFiles.importDocument(context,document("ok.map",valid))
        assertThrows(IllegalArgumentException::class.java) { OfflineFiles.importDocument(context,document("broken.map",ByteArray(100))) }
        assertArrayEquals(valid,OfflineFiles.map(context).readBytes())
        assertThrows(IllegalStateException::class.java) { OfflineFiles.importDocument(context,document("../../E85_N20.rd5",ByteArray(100))) }
        assertTrue(OfflineFiles.root(context).listFiles()!!.none { it.name.endsWith(".tmp") })
    }

    @Test fun stressRepeatedAtomicReplacementsDoNotLeavePartialData() {
        repeat(100) { index ->
            val bytes=ByteArray(128) { index.toByte() }
            OfflineFiles.importDocument(context,document("E85_N20.rd5",bytes))
            assertArrayEquals(bytes,File(OfflineFiles.segments(context),"E85_N20.rd5").readBytes())
        }
        assertEquals(1,OfflineFiles.segments(context).listFiles()!!.size)
        println("Offline data stress: 100 ContentResolver imports/atomic replacements; no server or phone used")
    }

    @Test fun refusesMultipleMapsInsteadOfSilentlyKeepingOnlyTheLast() {
        val uri=document("region.map","mapsforge binary OSM".toByteArray()+ByteArray(100))
        assertThrows(IllegalArgumentException::class.java) { OfflineFiles.importDocuments(context,listOf(uri,uri)) }
        assertFalse(OfflineFiles.map(context).exists())
    }
}
