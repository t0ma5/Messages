package messages.app

import android.app.job.JobParameters
import android.app.job.JobService
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

// Android starts it once a day, see AutoBackup
class BackupJob : JobService() {
    private var work: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val app = application as MessagesApp
        work = app.scope.launch {
            app.autoBackup.run()
            jobFinished(params, false)
        }
        return true
    }

    // Android needs the phone for something else. The next day will do.
    override fun onStopJob(params: JobParameters): Boolean {
        work?.cancel()
        return false
    }
}
