package com.inknote.app.data

import com.inknote.app.App
import org.json.*
import java.io.*
import java.net.*
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.security.cert.CertificateException
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.*

object LanSync {
    private const val PORT=48732
    private val sp get()=App.instance.getSharedPreferences("local-peer",0)
    private val running=AtomicBoolean()
    private val deviceId by lazy {
        // Resetting or replacing a tablet must not propagate an empty book list as deletions.
        val identity=File(App.instance.noBackupFilesDir,"local-device-id")
        if(!identity.exists()) Repo.atomicWrite(identity,java.util.UUID.randomUUID().toString().toByteArray())
        identity.readText()
    }
    val paired get()=sp.contains("peer")
    val status get()=sp.getString("status","尚未同步").orEmpty()
    fun forget() { sp.edit().clear().apply() }
    private fun dial(peer: JSONObject): SSLSocket {
        val pin=peer.getString("pin")
        val trust=object:X509TrustManager {
            override fun getAcceptedIssuers()=emptyArray<X509Certificate>()
            override fun checkClientTrusted(chain:Array<X509Certificate>,auth:String) { throw CertificateException() }
            override fun checkServerTrusted(chain:Array<X509Certificate>,auth:String) {
                val leaf=chain.firstOrNull() ?: throw CertificateException()
                if(MessageDigest.getInstance("SHA-256").digest(leaf.encoded).hex()!=pin) throw CertificateException("配对证书不匹配")
                leaf.checkValidity()
            }
        }
        val ctx=SSLContext.getInstance("TLS").apply { init(null,arrayOf(trust),null) }
        fun connect(host:String):SSLSocket? {
            if(!host.matches(Regex("[0-9.]{7,15}"))) return null
            val addr=InetAddress.getByName(host)
            if(!addr.isSiteLocalAddress && !addr.isLoopbackAddress) return null
            val s=ctx.socketFactory.createSocket() as SSLSocket
            return try {
                s.soTimeout=5000
                s.connect(InetSocketAddress(addr,PORT),1200)
                s.startHandshake()
                s.soTimeout=110000
                peer.put("last",host)
                s
            } catch(e:IOException) { s.close();null }
        }
        val hosts=peer.getJSONArray("host")
        (listOf(peer.optString("last")) + (0 until hosts.length()).map { hosts.getString(it) }).distinct().take(6).forEach {
            connect(it)?.let { socket->return socket }
        }
        DatagramSocket(PORT).use { udp ->
            udp.soTimeout=2400
            val pkt=DatagramPacket(ByteArray(150),150)
            try { udp.receive(pkt) } catch(_:SocketTimeoutException) {}
            if(String(pkt.data,0,pkt.length)=="InkNote-1 "+pin) connect(pkt.address.hostAddress.orEmpty())?.let { return it }
        }
        error("未连接到电脑，请检查局域网和电脑端的同步开关")
    }

    internal class EditorSession(val accept: (Exchange) -> Boolean, val refresh: (Exchange) -> Unit) {
        @Volatile var revision = ""
        @Volatile var generation = -1L
    }

    private fun <T> onMain(block: () -> T): T {
        val task = java.util.concurrent.FutureTask(java.util.concurrent.Callable { block() })
        App.main.post(task)
        return try { task.get() } catch (e: java.util.concurrent.ExecutionException) {
            throw (e.cause as? Exception ?: e)
        }
    }

    internal fun start(code:String?=null, canApply:()->Boolean, editor: EditorSession? = null, finish:(Boolean,String)->Unit) {
        if(!running.compareAndSet(false,true)) { finish(false,"同步正在进行");return }
        App.bg {
            val work=File(App.instance.filesDir,".lan-incoming")
            var ok=false
            val message=try {
                work.deleteRecursively()
                work.mkdirs()
                val peer=JSONObject(code ?: sp.getString("peer","{}")!!)
                require(peer.getString("app")=="InkNote-1" && peer.getString("token").length==64)
                val conflicts=dial(peer).use { socket ->
                    val src=DataInputStream(BufferedInputStream(socket.getInputStream()))
                    val dst=DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
                    fun send(v:Any) {
                        val b=v.toString().toByteArray()
                        dst.writeInt(b.size);dst.write(b)
                    }
                    fun read():String {
                        dst.flush()
                        val n=src.readInt()
                        require(n in 0..67108864)
                        return ByteArray(n).also { src.readFully(it) }.toString(Charsets.UTF_8)
                    }
                    fun checkReply(): JSONObject = JSONObject(read()).also { if(it.has("error")) error(it.getString("error")) }
                    fun strings(a:JSONArray)=(0 until a.length()).map { a.getString(it) }
                    val hello = JSONObject().put("token",peer.getString("token")).put("device",deviceId)
                    if (editor != null && editor.generation == Repo.libraryGeneration.get() && editor.revision.isNotEmpty()) {
                        hello.put("since", editor.revision)
                    }
                    send(hello)
                    val ready = checkReply()
                    check(ready.getBoolean("ready"))
                    if (ready.optBoolean("unchanged")) return@use 0
                    sp.edit().putString("peer",peer.toString()).apply()
                    val x=Exchange()
                    x.read()
                    val hashes=JSONObject()
                    val md=MessageDigest.getInstance("SHA-256")
                    for((k,v) in x.records) hashes.put(k,md.digest(v.toString().toByteArray()).hex())
                    send(hashes)
                    for(k in strings(JSONArray(read()))) send(x.records.getValue(k))
                    for(h in strings(JSONArray(read()))) {
                        val file=x.media.getValue(h)
                        dst.writeLong(file.length())
                        file.inputStream().use { it.copyTo(dst,65536) }
                    }
                    val delta=checkReply()
                    for(k in strings(delta.getJSONArray("remove"))) { x.changed.add(k.substringBefore('/'));x.records.remove(k) }
                    for(k in strings(delta.getJSONArray("put"))) { x.changed.add(k.substringBefore('/'));x.records[k]=JSONObject(read()) }
                    for(h in strings(delta.getJSONArray("media"))) {
                        require(h.matches(Regex("[a-f0-9]{64}")))
                        val f=File(work,h)
                        var n=src.readLong()
                        require(n in 0L..4294967296L && n<work.usableSpace)
                        val buf=ByteArray(65536)
                        f.outputStream().use { out ->
                            while(n>0) {
                                val size=minOf(n,buf.size.toLong()).toInt()
                                src.readFully(buf,0,size)
                                out.write(buf,0,size)
                                n-=size
                            }
                        }
                        check(f.sha()==h)
                        x.media[h]=f
                    }
                    val out=File(work,"incoming")
                    x.stage(out)
                    fun available() = canApply() && (editor?.accept?.invoke(x) != false)
                    if (!onMain { available() }) {
                        send(JSONObject().put("staged",false)); dst.flush()
                        if (onMain { canApply() } && editor != null) error("电脑端已移除或替换打开的文档，请返回书架同步")
                        error("等待编辑结束后重试")
                    }
                    x.prepare(out)
                    send(JSONObject().put("staged",true))
                    check(checkReply().getBoolean("commit"))
                    // Guard and install in a single main-loop turn: no pen-down, tab change
                    // or delayed local save can slip between the check and the new canvas.
                    val appliedAt = try {
                        onMain {
                            check(available() && x.unchanged()) { "本地编辑有变化，将自动重试" }
                            x.applyStage(out)
                            if (x.changed.isNotEmpty()) editor?.refresh?.invoke(x)
                            Repo.libraryGeneration.get()
                        }
                    } catch (ex: Exception) {
                        send(JSONObject().put("applied",false)); dst.flush(); throw ex
                    }
                    send(JSONObject().put("applied",true))
                    val reply = checkReply()
                    check(reply.getBoolean("ok"))
                    editor?.revision = reply.optString("revision")
                    editor?.generation = appliedAt
                    delta.getInt("conflicts")
                }
                ok=true
                "同步完成 · "+java.text.DateFormat.getDateTimeInstance().format(java.util.Date()) +
                    if(conflicts>0) " · 已保留 $conflicts 份冲突副本" else ""
            } catch(e:Exception) { "暂未同步 · "+(e.message ?: "请检查连接") }
            finally { work.deleteRecursively();running.set(false) }
            sp.edit().putString("status",message).apply()
            App.ui { finish(ok,message) }
        }
    }
}
