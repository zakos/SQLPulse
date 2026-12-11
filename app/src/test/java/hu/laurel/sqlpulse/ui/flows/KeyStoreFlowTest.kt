package hu.laurel.sqlpulse.ui.flows

import android.content.ClipData
import android.content.ClipboardManager
import android.net.Uri
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.data.db.KeyMaterialFormat
import hu.laurel.sqlpulse.data.db.SshKeyAlgorithm
import hu.laurel.sqlpulse.data.db.SshKeyEntity
import hu.laurel.sqlpulse.ui.keys.KeyDeleteCard
import hu.laurel.sqlpulse.ui.keys.KeyImportCard
import hu.laurel.sqlpulse.ui.keys.KeyImportState
import hu.laurel.sqlpulse.ui.keys.KeyStoreController
import hu.laurel.sqlpulse.ui.keys.KeyStoreScreenContent
import hu.laurel.sqlpulse.ui.keys.PublicKeyCard
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class KeyStoreFlowTest : FlowTest() {

    private val keys = MutableStateFlow(listOf(LAPTOP, DEPLOY))
    private val importState = MutableStateFlow(KeyImportState())
    private val controller = mockk<KeyStoreController>(relaxed = true) {
        every { keys } returns this@KeyStoreFlowTest.keys
        every { importState } returns this@KeyStoreFlowTest.importState
    }
    private var backs = 0

    private val clipboard get() = context.getSystemService(ClipboardManager::class.java)

    private fun showKeys() = show { KeyStoreScreenContent(onBack = { backs++ }, viewModel = controller) }

    private fun openMenuOf(index: Int) {
        compose.onAllNodes(hasContentDescription(str(R.string.key_actions)))[index].performClick()
    }

    @Test
    fun theKeysAreListedWithAlgorithmAndFingerprint() {
        showKeys()

        text("laptop-ed25519").assertIsDisplayed()
        text(LAPTOP.fingerprint).assertIsDisplayed()
        text("ED25519").assertIsDisplayed()
        text("RSA 4096").assertIsDisplayed()
        tapDescribed(str(R.string.cancel))
        assertEquals(1, backs)
    }

    @Test
    fun theMenuCopiesThePublicKey() {
        showKeys()

        openMenuOf(1)
        tap(str(R.string.key_public_copy))
        assertEquals(DEPLOY.publicKey, clipboard.primaryClip?.getItemAt(0)?.text?.toString())
    }

    @Test
    fun deletingAKeyAsksFirstShowingItsFingerprint() {
        showKeys()

        openMenuOf(0)
        tap(str(R.string.key_delete))
        inDialog(str(R.string.key_delete_title)).assertIsDisplayed()
        inDialog(LAPTOP.fingerprint).assertIsDisplayed()
        verify(exactly = 0) { controller.delete(any()) }

        inDialog(str(R.string.key_delete)).performClick()
        verify { controller.delete(LAPTOP) }
        compose.onNode(hasText(str(R.string.key_delete_title))).assertDoesNotExist()
    }

    @Test
    fun aCancelledDeleteKeepsTheKey() {
        showKeys()

        openMenuOf(1)
        tap(str(R.string.key_delete))
        inDialog(str(R.string.cancel)).performClick()
        verify(exactly = 0) { controller.delete(any()) }
        compose.onNode(hasText(str(R.string.key_delete_title))).assertDoesNotExist()
    }

    @Test
    fun importFromFileOpensThePickerForAnyTypeAndReadsTheFile() {
        showKeys()

        tap(str(R.string.key_import_file))
        val launch = results.launches.single()
        assertEquals(ActivityResultContracts.OpenDocument::class, launch.contract::class)
        assertArrayEquals(arrayOf("*/*"), launch.input as Array<*>)

        // The fake does not call back, so the import form (a dialog with text fields, which
        // Robolectric cannot settle) stays closed; the form itself is tested as a card below.
        val picked = Uri.parse("content://downloads/id_ed25519")
        results.answer(picked)
        verify { controller.loadFromUri(picked, any()) }
    }

    @Test
    fun aFailureOutsideTheFormIsShownOnceAndCleared() {
        showKeys()

        importState.value = KeyImportState(error = "A kulcsot 2 kapcsolat használja")
        text("A kulcsot 2 kapcsolat használja").assertIsDisplayed()
        // The message is cleared once the snackbar has had its time on screen.
        compose.mainClock.advanceTimeBy(10_000)
        compose.waitForIdle()
        verify { controller.clearError() }
    }

    @Test
    fun anImportedKeyShowsItsPublicHalfToCopy() {
        showKeys()

        importState.value = KeyImportState(addedPublicKey = "ssh-ed25519 AAAAC3Nz új@telefon")
        inDialog(str(R.string.key_imported_title)).assertIsDisplayed()
        inDialog(str(R.string.key_public_copy)).performClick()

        assertEquals("ssh-ed25519 AAAAC3Nz új@telefon", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
        verify { controller.dismissImportState() }
    }

    @Test
    fun aGeneratedKeySaysWhereItsPublicHalfGoes() {
        showKeys()

        importState.value = KeyImportState(addedPublicKey = "ssh-ed25519 AAAAC3Nz", addedKeyGenerated = true)
        inDialog(str(R.string.key_generated_title)).assertIsDisplayed()
        inDialog(str(R.string.key_add_to_authorized_keys)).assertIsDisplayed()
        inDialog(str(R.string.cancel)).performClick()
        verify { controller.dismissImportState() }
    }

    @Test
    fun noKeysOffersTheImport() {
        keys.value = emptyList()
        showKeys()

        text(str(R.string.keys_empty_title)).assertIsDisplayed()
        compose.onNode(hasText(str(R.string.keys_empty_action)) and hasClickAction()).assertIsDisplayed()
    }

    private companion object {
        val LAPTOP = SshKeyEntity(
            1, "laptop-ed25519", SshKeyAlgorithm.ED25519, 256, "SHA256:q3Vx0kLr2cX7yQmN8pT5sLd0Fj1aB9fKc",
            KeyMaterialFormat.ED25519_SEED, ByteArray(0), "ssh-ed25519 AAAAlaptop", 0,
        )
        val DEPLOY = SshKeyEntity(
            2, "deploy-rsa", SshKeyAlgorithm.RSA, 4096, "SHA256:Zt8mW1pQ4rV6yX2cB9nK5sLd7Fj3aH0gE",
            KeyMaterialFormat.entries.last(), ByteArray(0), "ssh-rsa AAAAdeploy", 0,
        )
    }
}

/** The import form, drawn as the card the dialog holds (see [FlowTest] on dialogs with text fields). */
class KeyImportCardFlowTest : FlowTest() {

    private val state = MutableStateFlow(KeyImportState())
    private var keyText = ""
    private val imported = mutableListOf<Pair<String, String?>>()
    private val generated = mutableListOf<String>()
    private var picks = 0
    private var dismissed = 0

    private val clipboard get() = context.getSystemService(ClipboardManager::class.java)

    private fun showCard() = show {
        // The screen holds the key text; here the test does, as the screen would.
        val current = remember { mutableStateOf(keyText) }
        val shown by state.collectAsState()
        KeyImportCard(
            state = shown,
            keyText = current.value,
            onKeyTextChanged = { current.value = it; keyText = it },
            onPickFile = { picks++ },
            onImport = { name, passphrase -> imported += name to passphrase?.concatToString() },
            onGenerate = { generated += it },
            onDismiss = { dismissed++ },
        )
    }

    private fun importButton() = compose.onNode(hasText(str(R.string.keys_empty_action)) and hasClickAction())

    @Test
    fun importWaitsForTheKeyTextThenClearsTheClipboard() {
        clipboard.setPrimaryClip(ClipData.newPlainText("", "-----BEGIN OPENSSH PRIVATE KEY-----"))
        showCard()

        importButton().assertIsNotEnabled()
        field(str(R.string.key_name)).performTextInput("laptop")
        compose.onNode(hasSetTextAction() and hasText(str(R.string.key_import_paste))).performTextInput(KEY)
        assertEquals(KEY, keyText)

        importButton().assertIsEnabled().performClick()
        assertEquals(listOf("laptop" to null), imported)
        // §6: a pasted private key must not stay on the clipboard.
        assertEquals("", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
    }

    @Test
    fun anEncryptedKeyAsksForItsPassphrase() {
        keyText = KEY
        state.value = KeyImportState(needsPassphrase = true)
        showCard()

        field(str(R.string.key_passphrase)).performTextInput("titok")
        importButton().performClick()
        assertEquals(listOf("" to "titok"), imported)
    }

    @Test
    fun afterTooManyWrongPassphrasesTheFormWaits() {
        keyText = KEY
        state.value = KeyImportState(needsPassphrase = true, lockedForSeconds = 12, error = "Várj 12 másodpercet")
        showCard()

        text("Várj 12 másodpercet").assertIsDisplayed()
        // A disabled field offers no text input, so it is found by its label alone.
        compose.onNode(hasText(str(R.string.key_passphrase))).assertIsNotEnabled()
        importButton().assertIsNotEnabled()
    }

    @Test
    fun whileBusyImportIsOff() {
        keyText = KEY
        state.value = KeyImportState(busy = true)
        showCard()
        importButton().assertIsNotEnabled()
    }

    @Test
    fun generateAndPickFileAndCancelReachTheirCallbacks() {
        showCard()

        field(str(R.string.key_name)).performTextInput("telefon")
        tap(str(R.string.key_generate))
        tap(str(R.string.key_import_file))
        tap(str(R.string.cancel))

        assertEquals(listOf("telefon"), generated)
        assertEquals(1, picks)
        assertEquals(1, dismissed)
        assertNull(imported.firstOrNull())
    }

    private companion object {
        const val KEY = "-----BEGIN OPENSSH PRIVATE KEY-----\nb3BlbnNzaC1rZXktdjE=\n-----END OPENSSH PRIVATE KEY-----"
    }
}

/** The two cards the key store's dialogs hold, as the screenshots draw them. */
class KeyCardsFlowTest : FlowTest() {

    @Test
    fun theDeleteCardConfirmsOrCancels() {
        var confirmed = 0
        var cancelled = 0
        show { KeyDeleteCard("laptop", "SHA256:abc", onConfirm = { confirmed++ }, onDismiss = { cancelled++ }) }

        text(str(R.string.key_delete_body, "laptop")).assertIsDisplayed()
        tap(str(R.string.key_delete))
        tap(str(R.string.cancel))
        assertEquals(1, confirmed)
        assertEquals(1, cancelled)
    }

    @Test
    fun thePublicKeyCardCopies() {
        var copies = 0
        show { PublicKeyCard("ssh-ed25519 AAAA", generated = false, onCopy = { copies++ }, onDismiss = {}) }

        text(str(R.string.key_imported_body)).assertIsDisplayed()
        tap(str(R.string.key_public_copy))
        assertEquals(1, copies)
    }
}
