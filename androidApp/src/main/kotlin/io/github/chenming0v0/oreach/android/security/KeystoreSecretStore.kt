// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import io.github.chenming0v0.oreach.SecretStore
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class KeystoreSecretStore(context: Context) : SecretStore {
    private val directory = File(context.noBackupFilesDir, "secrets-v1")
    private val keyStore by lazy { KeyStore.getInstance("AndroidKeyStore").apply { load(null) } }

    @Synchronized
    override fun read(key: String): String? {
        val file = fileFor(key)
        if (!file.baseFile.exists() && !File(file.baseFile.path + ".bak").exists()) return null
        return guarded {
            val packed = file.readFully()
            check(packed.size >= 29 && packed[0] == 1.toByte())
            val secret = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
                ?: error("missing key")
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secret, GCMParameterSpec(128, packed.copyOfRange(1, 13)))
            cipher.updateAAD(key.toByteArray(Charsets.UTF_8))
            cipher.doFinal(packed.copyOfRange(13, packed.size)).toString(Charsets.UTF_8)
        }
    }

    @Synchronized
    override fun write(key: String, value: String) = guarded {
        check(directory.isDirectory || directory.mkdirs())
        val secret = (keyStore.getKey(KEY_ALIAS, null) as? SecretKey) ?: run {
            // 存在旧密文时不能静默更换密钥，否则会丢失设备身份。
            check(directory.listFiles().isNullOrEmpty())
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
                init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256).build())
            }.generateKey()
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secret)
        cipher.updateAAD(key.toByteArray(Charsets.UTF_8))
        val encrypted = byteArrayOf(1) + cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        val file = fileFor(key)
        val output = file.startWrite()
        try {
            output.write(encrypted)
            file.finishWrite(output)
        } catch (failure: Exception) {
            file.failWrite(output)
            throw failure
        }
    }

    @Synchronized
    override fun delete(key: String) = guarded { deleteAtomicFileAndVerify(fileFor(key)) }

    private fun fileFor(key: String): AtomicFile {
        require(key.isNotBlank()) { "安全存储键不能为空" }
        val hash = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        return AtomicFile(File(directory, "$hash.bin"))
    }

    private inline fun <T> guarded(action: () -> T): T = try {
        action()
    } catch (_: Exception) {
        // 不附带底层异常，避免将凭据或文件内容写入诊断输出。
        throw IllegalStateException("安全存储不可用或密钥已失效，请检查设备安全设置并重新配置凭据。")
    }

    companion object { private const val KEY_ALIAS = "oreach.control2.secrets.v1" }
}

internal fun deleteAtomicFileAndVerify(
    file: AtomicFile,
    delete: (AtomicFile) -> Unit = { it.delete() },
    lstat: (String) -> Unit = { path ->
        Os.lstat(path)
        Unit
    },
) {
    delete(file)
    val basePath = file.baseFile.path
    listOf(basePath, "$basePath.new", "$basePath.bak").forEach { path ->
        val missing = try {
            lstat(path)
            false
        } catch (failure: ErrnoException) {
            if (failure.errno == OsConstants.ENOENT) true else throw failure
        }
        check(missing) { "AtomicFile删除后仍有残留文件" }
    }
}
