package io.github.sim7b.tele.data.model

/**
 * How much the app keeps in memory, from what Android gives it on this device (the largest heap it may use, the
 * large heap asked in the manifest included). Read once at the start; the caches size themselves from it, and
 * the system's memory warnings empty them (see [MemoryBudget.Tier]).
 */
data class MemoryBudget(
    val tier: Tier,
    // Share of the heap for the decoded images (Coil takes a quarter by default)
    val imageShare: Double,
    // Images in 2 bytes a pixel instead of 4 for the opaque ones
    val compactImages: Boolean,
    // Movies and series tabs (filters) kept prepared
    val browseViews: Int,
    // Sheets of titles kept built
    val details: Int,
    // The movies and series library dropped as soon as the app is left (read again from the device next time)
    val releaseVodWhenHidden: Boolean
) {
    enum class Tier { LOW, MEDIUM, HIGH }

    /** What the device gives and what is kept, for the logs (sizes in MB, nothing else of the device). */
    fun describe(maxHeapBytes: Long, totalRamBytes: Long, lowRamDevice: Boolean, lowEnd: Boolean): String =
        "Memory: tier $tier, heap ${maxHeapBytes / MB} MB, RAM ${totalRamBytes / MB} MB, low RAM $lowRamDevice, " +
            "low end $lowEnd, images ${(imageShare * 100).toInt()}% of the heap, $browseViews tabs, $details sheets kept"

    companion object {
        private const val MB = 1024L * 1024

        // Below, a heap where a library of tens of thousands of titles and the images do not fit together
        const val LOW_HEAP = 200 * MB
        const val HIGH_HEAP = 400 * MB

        /** The budget for a heap of [maxHeapBytes] (Runtime.maxMemory) on a device declared low on memory or not. */
        fun of(maxHeapBytes: Long, lowRamDevice: Boolean): MemoryBudget = when {
            lowRamDevice || maxHeapBytes in 1 until LOW_HEAP ->
                MemoryBudget(Tier.LOW, imageShare = 0.10, compactImages = true, browseViews = 2, details = 10, releaseVodWhenHidden = true)
            maxHeapBytes in LOW_HEAP until HIGH_HEAP ->
                MemoryBudget(Tier.MEDIUM, imageShare = 0.15, compactImages = false, browseViews = 4, details = 20, releaseVodWhenHidden = false)
            else ->
                MemoryBudget(Tier.HIGH, imageShare = 0.20, compactImages = false, browseViews = 8, details = 40, releaseVodWhenHidden = false)
        }

        /** The budget of this device, set by the application at its start. */
        @Volatile
        var current: MemoryBudget = of(Runtime.getRuntime().maxMemory(), lowRamDevice = false)
    }
}

/**
 * What to give back when the system asks ([android.content.ComponentCallbacks2] levels): the caches built again at
 * once ([caches]), the movies and series library ([library], never while it is shown).
 */
data class MemoryTrim(val caches: Boolean, val library: Boolean) {
    companion object {
        // ComponentCallbacks2 levels (the constants of Android, written here to be tested on the JVM): while the app
        // runs (5 to 15), then once it is left (20: its screens hidden, 40 and more: in the list of the background
        // apps, the next ones to be closed)
        const val RUNNING_LOW = 10
        const val RUNNING_CRITICAL = 15
        const val UI_HIDDEN = 20
        const val BACKGROUND = 40

        fun of(level: Int, budget: MemoryBudget, vodShown: Boolean): MemoryTrim {
            val runningShort = level in RUNNING_LOW..RUNNING_CRITICAL
            // Left: the decoded images go everywhere; the library stays for a quick return, unless the heap is small
            // or the app is now among the background ones
            val caches = runningShort || level >= UI_HIDDEN
            val library = !vodShown && (runningShort || level >= BACKGROUND || (level >= UI_HIDDEN && budget.releaseVodWhenHidden))
            return MemoryTrim(caches, library)
        }
    }
}
