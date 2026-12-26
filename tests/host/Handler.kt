package android.os

class Looper {
    companion object {
        private val main = Looper()
        @JvmStatic fun getMainLooper() = main
    }
}

class Handler(val looper: Looper) {
    fun post(job: Runnable): Boolean {
        job.run()
        return true
    }
}
