package de.danielscholz.fileSync.common

import java.lang.management.ManagementFactory
import java.lang.management.MemoryNotificationInfo
import java.lang.management.MemoryType
import javax.management.Notification
import javax.management.NotificationEmitter
import javax.management.NotificationListener
import javax.management.openmbean.CompositeData


class LowMemoryListener : NotificationListener {

    override fun handleNotification(notification: Notification, handback: Any?) {
        if (notification.type == MemoryNotificationInfo.MEMORY_THRESHOLD_EXCEEDED ||
            notification.type == MemoryNotificationInfo.MEMORY_COLLECTION_THRESHOLD_EXCEEDED
        ) {
            val info = MemoryNotificationInfo.from(notification.userData as CompositeData)
            println(
                "ERROR: Memory usage threshold reached in pool '${info.poolName}': " +
                        "${info.usage.used.formatAsFileSize()} of ${info.usage.max.formatAsFileSize()}"
            )
            println("shutting down..")
            Global.cancel = true
        }
    }
}

private var registered = false

/**
 * Registers a listener that sets [Global.cancel] when a heap memory pool exceeds [thresholdFactor] of its maximum size.
 * Uses the collection usage threshold (live data after GC) as well as the usage threshold (current usage) where supported.
 */
fun registerLowMemoryListener(thresholdFactor: Double = 0.9) {
    if (registered) return

    val pools = ManagementFactory.getMemoryPoolMXBeans()
        .filter { it.type == MemoryType.HEAP && it.usage.max > 0 } // max may be -1 (undefined)

    var anyThresholdSet = false
    for (pool in pools) {
        val threshold = (pool.usage.max * thresholdFactor).toLong()
        if (pool.isCollectionUsageThresholdSupported) {
            pool.collectionUsageThreshold = threshold
            anyThresholdSet = true
        }
        if (pool.isUsageThresholdSupported) {
            pool.usageThreshold = threshold
            anyThresholdSet = true
        }
    }

    if (anyThresholdSet) {
        (ManagementFactory.getMemoryMXBean() as NotificationEmitter)
            .addNotificationListener(LowMemoryListener(), null, null)
        registered = true
    } else {
        println("ERROR: Low memory listener could NOT be registered!")
    }
}
