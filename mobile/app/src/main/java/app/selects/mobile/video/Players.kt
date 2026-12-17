package app.selects.mobile.video

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer

/**
 * Every video player in the app. Left to itself a player reads 50 seconds ahead, up to 144 MB, which
 * suits the internet. These videos are on the phone, where a few seconds is plenty, and two of them
 * can be open at once.
 */
object Players {
    const val AHEAD_BYTES = 24 * 1024 * 1024

    @androidx.annotation.OptIn(UnstableApi::class)
    fun builder(context: Context): ExoPlayer.Builder =
        ExoPlayer.Builder(context)
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(2_500, 5_000, 500, 1_000)
                    .setTargetBufferBytes(AHEAD_BYTES)
                    .setPrioritizeTimeOverSizeThresholds(false)
                    .build()
            )
}
