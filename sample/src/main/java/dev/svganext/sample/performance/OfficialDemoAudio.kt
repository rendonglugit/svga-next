// SPDX-License-Identifier: Apache-2.0
package dev.svganext.sample.performance

/**
 * The frozen upstream SoundManager iterates a mutable callback map for global
 * volume changes. Initialize/mute before the first upstream parser, not per
 * asset, and never clear that process-global map while a decode may be pending.
 * All upstream profiler/benchmark calls are silent; individual entities unload
 * their samples when closed. No upstream source or comparison engine is patched.
 */
internal object OfficialDemoAudio {
    private var initialized = false

    @Synchronized fun ensureMuted() {
        if (initialized) return
        dev.svganext.upstream.SVGASoundManager.init()
        dev.svganext.upstream.SVGASoundManager.setVolume(0f)
        initialized = true
    }
}
