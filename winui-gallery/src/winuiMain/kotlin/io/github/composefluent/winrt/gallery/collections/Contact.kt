// Copyright (c) Microsoft Corporation. Licensed under the MIT License.
package io.github.composefluent.winrt.gallery.collections

import io.github.composefluent.winrt.runtime.await
// #if WINUI3
import io.github.composefluent.winrt.runtime.WindowsAppSdkDeployment
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
// #endif
import windows.foundation.Uri
import windows.storage.*

internal class Contact(val FirstName: String, val LastName: String, val Company: String) {
    val Name: String get() = "$FirstName $LastName"
    override fun toString(): String = "$Name, $Company"
    companion object {
        private suspend fun openContacts(): StorageFile {
            val asset = "Assets/SampleMedia/Contacts.txt"
            // #if WINUI3
            // Unpackaged desktop hosts stage assets next to the launcher without an ms-appx identity.
            // StorageFile.getFileFromPathAsync rejects '/' and '\\?\' prefixes on Windows (0x800700A1).
            val path = WindowsAppSdkDeployment.discoverRuntimeAssetsRoot()
                ?.let { Path(it, "Assets", "SampleMedia", "Contacts.txt") }
            if (path != null && SystemFileSystem.exists(path)) {
                val winPath = path.toString().removePrefix("""\\?\""").replace('/', '\\')
                return checkNotNull(StorageFile.getFileFromPathAsync(winPath)!!.await())
            }
            // #endif
            return checkNotNull(StorageFile.getFileFromApplicationUriAsync(Uri("ms-appx:///$asset"))!!.await())
        }
        suspend fun GetContactsAsync(): List<Contact> {
            val file = openContacts()
            return FileIO.readLinesAsync(file)!!.await()!!.chunked(3).filter { it.size == 3 }.map { Contact(it[0], it[1], it[2]) }
        }
    }
}

internal class GroupInfoList(val Key: String, private val values: List<Contact>) : AbstractList<Contact>() {
    override val size: Int get() = values.size
    override fun get(index: Int): Contact = values[index]
    override fun toString(): String = "Group $Key"
}

internal class Message(val MsgText: String, val MsgDateTime: kotlin.time.Instant, var MsgAlignment: microsoft.ui.xaml.HorizontalAlignment) {
    override fun toString(): String = "$MsgDateTime $MsgText"
}
