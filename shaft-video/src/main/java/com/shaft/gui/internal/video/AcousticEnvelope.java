package com.shaft.gui.internal.video;

/**
 * 5-point acoustic envelope and mono-safety metrics for {@code ce-sfx-manifest/v1}.
 *
 * @param audibleStartSec timestamp in seconds where audio crosses the audible floor ({@code -60 dBFS})
 * @param onsetSec timestamp in seconds where audio crosses the onset threshold ({@code -24 dB} below peak)
 * @param peakSec timestamp in seconds of the absolute sample peak
 * @param bodyEndSec timestamp in seconds where audio falls below the body threshold ({@code -20 dB} below peak)
 * @param audibleEndSec timestamp in seconds where audio falls below the audible floor
 * @param short150msRmsDbfs maximum 150 ms sliding RMS level in dBFS
 * @param samplePeakDbfs absolute sample peak level in dBFS
 * @param stereoCorrelation Pearson stereo channel correlation in {@code [-1.0, 1.0]} ({@code 1.0} for mono)
 * @param monoFoldDownDeltaDb RMS energy delta in dB when folding multi-channel audio down to mono
 */
public record AcousticEnvelope(
        double audibleStartSec,
        double onsetSec,
        double peakSec,
        double bodyEndSec,
        double audibleEndSec,
        double short150msRmsDbfs,
        double samplePeakDbfs,
        double stereoCorrelation,
        double monoFoldDownDeltaDb) {

    /**
     * Checks whether all 5 envelope timestamps are finite, non-negative, and monotonically non-decreasing.
     *
     * @return {@code true} when {@code 0 <= audibleStartSec <= onsetSec <= peakSec <= bodyEndSec <= audibleEndSec}
     */
    public boolean hasValidOrdering() {
        return allFinite(audibleStartSec, onsetSec, peakSec, bodyEndSec, audibleEndSec)
                && audibleStartSec >= 0.0
                && audibleStartSec <= onsetSec
                && onsetSec <= peakSec
                && peakSec <= bodyEndSec
                && bodyEndSec <= audibleEndSec;
    }

    private static boolean allFinite(double... values) {
        for (double v : values) {
            if (!Double.isFinite(v)) {
                return false;
            }
        }
        return true;
    }
}
