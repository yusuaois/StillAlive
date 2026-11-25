package com.yusuaois.stillalive.core.runtime

import com.yusuaois.stillalive.core.datahub.DataHub
import com.yusuaois.stillalive.core.model.activity.ActivityClass
import com.yusuaois.stillalive.core.model.activity.Posture
import com.yusuaois.stillalive.core.model.data.Event
import com.yusuaois.stillalive.core.model.data.PostureSnapshot
import com.yusuaois.stillalive.core.model.id.PluginId
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The single write path of L2 activity data (class, posture, placement, sensing status, posture changes, snapshot).
 * Live sensing and synthetic feeds (posture timeline, history pre-roll) both write here, so plugins cannot tell them apart.
 */
class ActivityRecorder(private val hub: DataHub) {
    private val mutex = Mutex()
    private var activityClass: ActivityClass? = null
    private var posture: Posture? = null
    private var postureSince = 0L
    private var placement: String? = null
    private var sensing = false

    val isSensing: Boolean get() = sensing

    /**
     * Records [activityClass] / [posture] from event time [at] (window start, epoch ms); [updatedAt] is the observation
     * time (window end). [placement] is null when unknown (v1 model, synthetic). Unchanged values only refresh the snapshot.
     */
    suspend fun record(
        at: Long,
        activityClass: ActivityClass,
        posture: Posture,
        confidence: Float,
        updatedAt: Long = at,
        placement: String? = null,
    ) = mutex.withLock {
        if (!sensing) startSensing(at)
        val start = maxOf(at, postureSince)
        if (placement != this.placement) {
            hub.setState(CoreIds.PLACEMENT, placement, start)
            this.placement = placement
        }
        if (activityClass != this.activityClass) {
            hub.setState(CoreIds.ACTIVITY_CLASS, activityClass.name, start, confidence)
            this.activityClass = activityClass
        }
        if (posture != this.posture) {
            val previous = this.posture
            hub.setState(CoreIds.POSTURE, posture.name, start, confidence)
            hub.appendEvent(
                Event(
                    type = CoreIds.POSTURE_CHANGED, at = start, source = PluginId.CORE,
                    payload = buildJsonObject {
                        if (previous == null) put("from", JsonNull) else put("from", previous.name)
                        put("to", posture.name)
                        put("confidence", confidence.toDouble())
                        put("previousDurationMs", if (previous == null) 0L else start - postureSince)
                    },
                ),
            )
            this.posture = posture
            postureSince = start
        }
        hub.updatePosture(PostureSnapshot(posture, activityClass, confidence, postureSince, maxOf(updatedAt, start), sensing = true))
    }

    /** Sensing stopped (source ended, session stops): closes the open activity segments at [at]. */
    suspend fun stop(at: Long) = mutex.withLock {
        if (!sensing && activityClass == null && posture == null) return@withLock
        hub.setState(CoreIds.ACTIVITY_CLASS, null, at)
        hub.setState(CoreIds.POSTURE, null, at)
        if (placement != null) hub.setState(CoreIds.PLACEMENT, null, at)
        hub.setState(CoreIds.SENSING_STATUS, null, at)
        placement = null
        activityClass = null
        posture = null
        postureSince = at
        sensing = false
        hub.updatePosture(PostureSnapshot.unknown(at))
    }

    private suspend fun startSensing(at: Long) {
        hub.setState(CoreIds.SENSING_STATUS, "RUNNING", at)
        sensing = true
    }
}
