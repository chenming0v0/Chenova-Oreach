// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.security

import android.content.ContextWrapper
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest

@RunWith(AndroidJUnit4::class)
class AtomicFileDeleteCheckTest {
    @Test
    fun baseFileResidueAfterSilentDeleteIsFailure() = withAtomicFile { file ->
        file.baseFile.writeBytes(byteArrayOf(1))
        assertDeleteReported(file, file.baseFile)
    }

    @Test
    fun newAndBackupResidueAfterSilentDeleteAreFailures() {
        listOf(".new", ".bak").forEach { suffix ->
            withAtomicFile { file ->
                val residue = File(file.baseFile.path + suffix)
                residue.writeBytes(byteArrayOf(1))
                assertDeleteReported(file, residue)
            }
        }
    }

    @Test
    fun noAtomicFileArtifactsIsSuccess() = withAtomicFile { file ->
        assertFalse(file.baseFile.exists())
        deleteAtomicFileAndVerify(file)
        assertFalse(file.baseFile.exists())
    }

    @Test
    fun nonEnoentLstatErrorsAreFailuresAtEveryAtomicPath() = withAtomicFile { file ->
        val basePath = file.baseFile.path
        val paths = listOf(basePath, "$basePath.new", "$basePath.bak")
        listOf(OsConstants.EACCES, OsConstants.EIO).forEach { errno ->
            paths.forEach { failingPath ->
                try {
                    deleteAtomicFileAndVerify(file, delete = {}, lstat = { path ->
                        throw ErrnoException(
                            "lstat",
                            if (path == failingPath) errno else OsConstants.ENOENT,
                        )
                    })
                    fail("查询错误必须进入安全存储失败路径")
                } catch (failure: ErrnoException) {
                    assertEquals(errno, failure.errno)
                }
            }
        }
    }

    @Test
    fun inaccessibleParentIsReportedBySecretStore() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.cacheDir, "atomic-lstat-${System.nanoTime()}")
        assertTrue(directory.mkdir())
        val secretsDirectory = File(directory, "secrets-v1")
        assertTrue(secretsDirectory.mkdir())
        val key = "atomic-lstat-test-key"
        val fileName = MessageDigest.getInstance("SHA-256")
            .digest(key.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) } + ".bin"
        File(secretsDirectory, fileName).writeBytes(byteArrayOf(1))
        val storeContext = object : ContextWrapper(context) {
            override fun getNoBackupFilesDir(): File = directory
        }
        var permissionsRestricted = false
        try {
            Os.chmod(secretsDirectory.path, 0)
            permissionsRestricted = true
            try {
                KeystoreSecretStore(storeContext).delete(key)
                fail("不可遍历父目录的查询失败必须映射为安全存储异常")
            } catch (failure: IllegalStateException) {
                assertEquals(
                    "安全存储不可用或密钥已失效，请检查设备安全设置并重新配置凭据。",
                    failure.message,
                )
            }
        } finally {
            if (permissionsRestricted) Os.chmod(secretsDirectory.path, 0x1C0)
            secretsDirectory.listFiles().orEmpty().forEach { assertTrue(it.delete()) }
            assertTrue(secretsDirectory.delete())
            assertTrue(directory.delete())
        }
    }

    private fun assertDeleteReported(file: AtomicFile, residue: File) {
        var deleteReturned = false
        try {
            deleteAtomicFileAndVerify(
                file,
                delete = { deletedFile ->
                    assertSame(file, deletedFile)
                    assertTrue("注入的删除动作应保留测试残留", residue.exists())
                    // 模拟底层 File.delete() 返回 false、AtomicFile.delete() 仍正常返回。
                    deleteReturned = true
                },
            )
            fail("删除后仍有文件时必须报告安全存储失败")
        } catch (_: IllegalStateException) {
            assertTrue(deleteReturned)
            assertTrue("测试残留必须仍可观察", residue.exists())
        }
    }

    private fun withAtomicFile(block: (AtomicFile) -> Unit) {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val directory = File(cache, "atomic-delete-${System.nanoTime()}")
        assertTrue(directory.mkdir())
        try {
            block(AtomicFile(File(directory, "secret.bin")))
        } finally {
            directory.listFiles().orEmpty().forEach { assertTrue(it.delete()) }
            assertTrue(directory.delete())
        }
    }
}
