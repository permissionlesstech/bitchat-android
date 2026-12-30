package com.bitchat.android.nostr.relay

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Job

/** Connection attempts that depend on the live location, so that losing access cancels them. */
internal class LiveLocationConnectionJobs {
    private val liveLocationConnectionJobs = ConcurrentHashMap.newKeySet<Job>()

    /** Does nothing for a job without a token. */
    fun track(job: Job, liveLocationToken: Long?) {
        if (liveLocationToken != null) {
            liveLocationConnectionJobs.add(job)
            job.invokeOnCompletion { liveLocationConnectionJobs.remove(job) }
        }
    }

    fun cancelAll() {
        liveLocationConnectionJobs.forEach(Job::cancel)
        liveLocationConnectionJobs.clear()
    }
}
