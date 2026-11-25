package com.tgwgroup.MiRearScreenSwitcher.lyrics;

/**
 * Reusable mutable audio energy & beat snapshot populated without heap allocations
 * for 60-120fps Choreographer kinetic typography rendering.
 */
public final class AudioEnergySnapshot {
    public float bass;
    public float mid;
    public float high;
    public float overall;
    public float beatImpulse;
    public float estimatedBpm = 112f;
    public boolean usingLiveAudio;

    public void reset() {
        this.bass = 0f;
        this.mid = 0f;
        this.high = 0f;
        this.overall = 0f;
        this.beatImpulse = 0f;
        this.estimatedBpm = 112f;
        this.usingLiveAudio = false;
    }

    public void copyFrom(AudioEnergySnapshot src) {
        if (src == null) return;
        this.bass = src.bass;
        this.mid = src.mid;
        this.high = src.high;
        this.overall = src.overall;
        this.beatImpulse = src.beatImpulse;
        this.estimatedBpm = src.estimatedBpm;
        this.usingLiveAudio = src.usingLiveAudio;
    }
}
