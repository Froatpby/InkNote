package com.inknote.app.data

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import com.inknote.app.App
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Future

internal object Backups {
    const val JOB = 285010
    val prefs get() = App.instance.getSharedPreferences("nightly_backup",Context.MODE_PRIVATE)
    val location get() = prefs.getString("location","").orEmpty()
    fun shelf(): BackupShelf {
        val address = location
        val storage = when {
            address.isEmpty() -> LocalStorage(File(App.instance.noBackupFilesDir,"incremental"))
            address.startsWith("content://") -> TreeStorage(App.instance,Uri.parse(address))
            else -> DavStorage(address,prefs.getString("user","").orEmpty(),
                BackupPassword.reveal(prefs.getString("secret","").orEmpty()))
        }
        return BackupShelf(storage)
    }
    @Synchronized fun run(stopped: () -> Boolean = { false }): Int {
        val key = location
        try {
            val count = shelf().backup(prefs.getInt("keep",7),prefs.getBoolean("scratch",false)) { stopped() || key != location }
            if (key == location) {
                val time = SimpleDateFormat("MM-dd HH:mm",Locale.CHINA).format(Date())
                prefs.edit().putString("result","$time  ·  已检查，$count 份文档有更新").apply()
            }
            return count
        } catch (e: Exception) {
            if (key == location) prefs.edit().putString("result","上次未完成，请检查备份位置及权限").apply()
            throw e
        }
    }
    @Synchronized fun versions() = shelf().list()
    @Synchronized fun preview(v: BackupVersion) = shelf().preview(v)
    @Synchronized fun restore(v: BackupVersion) = shelf().restore(v)
    fun schedule() {
        val app = App.instance
        val scheduler = app.getSystemService(JobScheduler::class.java)
        if (!prefs.getBoolean("enabled",false)) {
            scheduler.cancel(JOB)
            return
        }
        val task = JobInfo.Builder(JOB,ComponentName(app,BackupJob::class.java))
            .setRequiresCharging(prefs.getBoolean("charging",false))
            .setPeriodic(24*60*60*1000L)
            .setPersisted(true)
        if (prefs.getBoolean("wifi",false)) {
            task.setRequiredNetwork(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build())
        } else if (location.startsWith("https://")) {
            task.setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
        }
        check(scheduler.schedule(task.build()) == JobScheduler.RESULT_SUCCESS) { "系统未能安排自动备份" }
    }
}

class BackupJob : JobService() {
    private var work: Future<*>? = null
    private var active: JobParameters? = null
    override fun onStartJob(params: JobParameters): Boolean {
        if (!Backups.prefs.getBoolean("enabled",false)) return false
        active = params
        work = App.io.submit {
            val result = runCatching { Backups.run { !Backups.prefs.getBoolean("enabled",false) } }
            App.ui {
                if (active === params) {
                    active = null
                    work = null
                    jobFinished(params,result.isFailure)
                }
            }
        }
        return true
    }
    override fun onStopJob(params: JobParameters): Boolean {
        if (active !== params) return false
        active = null
        work?.cancel(true)
        work = null
        return Backups.prefs.getBoolean("enabled",false)
    }
}
