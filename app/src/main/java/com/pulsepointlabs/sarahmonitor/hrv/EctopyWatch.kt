package com.pulsepointlabs.sarahmonitor.hrv

/** The live ectopy detector, fed from the strap's packets, ECG and motion; its named beats go to the alerts. */
object EctopyWatch {
    private val detector = EctopyDetector()
    private val lock = Any()

    fun onHeart(ms: Long, contact: Boolean?, rr: List<RrSampleEntity>): List<EctopyDetector.Event> = synchronized(lock) {
        detector.onContact(ms, contact)
        detector.onRr(ms, rr.map { it.rawIntervalMs })
        detector.poll(ms)
    }

    fun onEcg(samples: List<Pair<Long, Int>>) = synchronized(lock) { samples.forEach { (t, uv) -> detector.onEcg(t, uv) } }

    fun onActivity(activity: String?) = synchronized(lock) { detector.onActivity(activity) }
}
