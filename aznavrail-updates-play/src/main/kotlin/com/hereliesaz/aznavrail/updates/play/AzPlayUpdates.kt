package com.hereliesaz.aznavrail.updates.play

import android.app.Activity
import android.content.Context
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.install.model.UpdateAvailability
import com.hereliesaz.aznavrail.updates.AzPlayUpdateQuery
import com.hereliesaz.aznavrail.updates.AzPlayUpdateSource
import com.hereliesaz.aznavrail.updates.AzUpdateChannel
import com.hereliesaz.aznavrail.updates.AzUpdateOffer
import com.hereliesaz.aznavrail.updates.AzUpdateResult

/** Queries real Play update availability; include only in Play-distributed builds. */
object AzPlayUpdates : AzPlayUpdateSource, AzPlayUpdateQuery {
    override fun check(activity: Activity, callback: (AzUpdateOffer?) -> Unit) {
        query(activity) { callback((it as? AzUpdateResult.Available)?.offer) }
    }

    override fun query(context: Context, callback: (AzUpdateResult) -> Unit) {
        val channel = AzUpdateChannel.PLAY
        fun failed() = callback(AzUpdateResult.Failed(channel, "Could not check Google Play"))
        try {
            AppUpdateManagerFactory.create(context).appUpdateInfo
                .addOnSuccessListener { info ->
                    callback(when (info.updateAvailability()) {
                        UpdateAvailability.UPDATE_AVAILABLE -> AzUpdateResult.Available(
                            channel, AzUpdateOffer("Build ${info.availableVersionCode()}"),
                            "https://play.google.com/store/apps/details?id=${context.packageName}",
                        )
                        UpdateAvailability.UPDATE_NOT_AVAILABLE -> AzUpdateResult.UpToDate(channel)
                        else -> AzUpdateResult.Failed(channel, "Google Play did not report update availability")
                    })
                }
                .addOnFailureListener { failed() }
                .addOnCanceledListener { failed() }
        } catch (_: Exception) {
            failed()
        }
    }
}
