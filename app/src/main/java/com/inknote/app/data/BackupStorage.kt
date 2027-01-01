package com.inknote.app.data

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.*
import java.net.URL
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.net.ssl.HttpsURLConnection

internal interface BackupStorage {
    fun read(name: String): InputStream?
    fun exists(name: String): Boolean
    fun write(name: String, size: Long, transfer: (OutputStream) -> Unit)
    fun remove(name: String)
}

internal class LocalStorage(private val folder: File) : BackupStorage {
    override fun read(name: String): InputStream? = File(folder,name).takeIf(File::isFile)?.inputStream()
    override fun exists(name: String) = File(folder,name).isFile
    override fun write(name: String, size: Long, transfer: (OutputStream) -> Unit) =
        Repo.atomicWrite(File(folder,name)) { transfer(it) }
    override fun remove(name: String) { File(folder,name).delete() }
}

internal class TreeStorage(ctx: Context, private val tree: Uri) : BackupStorage {
    private val resolver = ctx.contentResolver
    private val id = DocumentsContract.getTreeDocumentId(tree)
    private val root = DocumentsContract.buildDocumentUriUsingTree(tree,id)
    private val files = mutableMapOf<String,Uri>()
    init {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree,id)
        val cols = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,DocumentsContract.Document.COLUMN_DISPLAY_NAME)
        val cursor = resolver.query(children,cols,null,null,null) ?: error("无法读取备份文件夹，请重新选择")
        cursor.use {
            while (it.moveToNext()) {
                val name = it.getString(1) ?: continue
                if (name.startsWith("cn28-")) {
                    check(name !in files) { "存在重名的备份文件，请改用独立文件夹" }
                    files[name] = DocumentsContract.buildDocumentUriUsingTree(tree,it.getString(0))
                }
            }
            check(!it.extras.getBoolean(DocumentsContract.EXTRA_LOADING)) { "文件夹仍在加载，请稍后重试" }
        }
    }
    override fun read(name: String): InputStream? = files[name]?.let {
        resolver.openInputStream(it) ?: error("备份文件无法打开")
    }
    override fun exists(name: String) = name in files
    override fun write(name: String, size: Long, transfer: (OutputStream) -> Unit) {
        val uri = files[name] ?: DocumentsContract.createDocument(resolver,root,"application/octet-stream",name)
            ?.also { created ->
                resolver.query(created,arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),null,null,null)?.use {
                    check(it.moveToFirst() && it.getString(0) == name) { "存储服务改变了文件名，请使用其他文件夹" }
                } ?: error("无法确认文件名")
                files[name] = created
            } ?: error("无法在所选目录创建文件")
        (resolver.openOutputStream(uri,"wt") ?: error("备份文件不可写")).use(transfer)
    }
    override fun remove(name: String) {
        files[name]?.let { if (DocumentsContract.deleteDocument(resolver,it)) files.remove(name) }
    }
}

internal class DavStorage(endpoint: String, user: String, password: String) : BackupStorage {
    private val base = URL(endpoint.trimEnd('/')+"/").also {
        require(it.protocol == "https" && it.host.isNotBlank() && it.userInfo == null && it.query == null && it.ref == null) {
            "请填写 HTTPS 文件夹地址，账号和密码分开输入"
        }
    }
    private val authorization = "Basic "+ Base64.encodeToString("$user:$password".toByteArray(),Base64.NO_WRAP)
    private fun open(name: String, method: String): HttpsURLConnection {
        val request = URL(base,name).openConnection() as HttpsURLConnection
        request.instanceFollowRedirects = false
        request.connectTimeout = 15000
        request.readTimeout = 60000
        request.useCaches = false
        request.requestMethod = method
        request.setRequestProperty("Authorization",authorization)
        request.setRequestProperty("Cache-Control","no-cache")
        return request
    }
    private fun HttpsURLConnection.accept(missing: Boolean = false): Boolean {
        val code = responseCode
        if (missing && code == 404) return false
        check(code in 200..299) { "WebDAV 返回 $code，请检查目录、权限及账号" }
        return true
    }
    override fun read(name: String): InputStream? {
        val request = open(name,"GET")
        try {
            if (!request.accept(true)) { request.disconnect(); return null }
            return object : FilterInputStream(request.inputStream) {
                override fun close() { try { super.close() } finally { request.disconnect() } }
            }
        } catch (e: Exception) { request.disconnect(); throw e }
    }
    override fun exists(name: String): Boolean {
        val request = open(name,"HEAD")
        return try { request.accept(true) } finally { request.disconnect() }
    }
    override fun write(name: String, size: Long, transfer: (OutputStream) -> Unit) {
        val request = open(name,"PUT")
        try {
            request.doOutput = true
            request.setFixedLengthStreamingMode(size)
            request.setRequestProperty("Content-Type","application/octet-stream")
            request.outputStream.buffered(65536).use(transfer)
            request.accept()
        } finally { request.disconnect() }
    }
    override fun remove(name: String) {
        val request = open(name,"DELETE")
        try { request.accept(true) } finally { request.disconnect() }
    }
}

internal object BackupPassword {
    private const val alias = "cn.dav.password.v1"
    private fun key(create: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias,null) as? SecretKey)?.let { return it }
        check(create) { "请重新输入 WebDAV 密码" }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        return generator.generateKey()
    }
    fun protect(value: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,key(true))
        return Base64.encodeToString(cipher.iv + cipher.doFinal(value.toByteArray()),Base64.NO_WRAP)
    }
    fun reveal(sealed: String): String {
        val data = Base64.decode(sealed,Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE,key(false),GCMParameterSpec(128,data,0,12))
        return cipher.doFinal(data,12,data.size-12).toString(Charsets.UTF_8)
    }
}
