package com.voxelboy;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;

import java.util.Locale;

final class EmulationRuntime implements AutoCloseable {
    private static final String TAG = "EmulationRuntime";
    private static final int SAMPLE_RATE = 44100;
    private static final int AUDIO_SHORTS_PER_FRAME_MAX = 4096;
    private static final long FRAME_NANOS = 16_742_706L;

    private final NativeEmulator emulator = new NativeEmulator();
    private final Object emulatorLock = new Object();
    private final Object snapshotLock = new Object();
    private final Object runLock = new Object();
    private final int[] frameScratch = new int[NativeEmulator.FRAME_WIDTH * NativeEmulator.FRAME_HEIGHT];
    private final int[] sceneScratch = new int[NativeEmulator.SCENE_INT_COUNT];
    private final short[] audioScratch = new short[AUDIO_SHORTS_PER_FRAME_MAX];
    private final int[] latestFrame = new int[frameScratch.length];
    private final int[] latestScene = new int[sceneScratch.length];
    private final AudioTrack audioTrack;
    private final Thread emulationThread;

    private volatile boolean running = true;
    private volatile boolean resumed;
    private volatile boolean automationPaused;
    private volatile boolean romLoaded;
    private volatile boolean snapshotReady;
    private volatile long measuredFrames;
    private volatile long measuredAudioShorts;
    private volatile long measurementStartedNanos = System.nanoTime();

    EmulationRuntime() {
        audioTrack = createAudioTrack();
        emulationThread = new Thread(this::runLoop, "VoxelBoy-Emulation");
        emulationThread.start();
    }

    /** Must be called before {@link #loadRom}; the core requires a boot ROM to start. */
    void setBootRoms(byte[] dmg, byte[] cgb) {
        synchronized (emulatorLock) {
            emulator.setBootRom(NativeEmulator.BOOT_ROM_DMG, dmg);
            emulator.setBootRom(NativeEmulator.BOOT_ROM_CGB, cgb);
        }
    }

    boolean loadRom(byte[] rom, boolean forceDmg, String savePath) {
        boolean loaded;
        synchronized (emulatorLock) {
            loaded = emulator.loadRom(rom, forceDmg, savePath);
        }
        romLoaded = loaded;
        clearSnapshot();
        wakeRunner();
        return loaded;
    }

    boolean isRomLoaded() {
        return romLoaded;
    }

    void setButtons(int buttonMask) {
        synchronized (emulatorLock) {
            if (romLoaded) {
                emulator.setButtons(buttonMask);
            }
        }
    }

    void saveRam() {
        synchronized (emulatorLock) {
            if (romLoaded) {
                emulator.saveRam();
            }
        }
    }

    boolean saveState(String statePath) {
        synchronized (emulatorLock) {
            return romLoaded && emulator.saveState(statePath);
        }
    }

    boolean loadState(String statePath) {
        boolean loaded;
        synchronized (emulatorLock) {
            loaded = romLoaded && emulator.loadState(statePath);
        }
        if (loaded) {
            clearSnapshot();
            wakeRunner();
        }
        return loaded;
    }

    void stepFrameForAutomation() {
        if (!automationPaused || !romLoaded) {
            return;
        }
        synchronized (emulatorLock) {
            if (!romLoaded) {
                return;
            }
            int sampleCount = emulator.stepFrame(frameScratch, audioScratch);
            emulator.fillSceneData(sceneScratch);
            measuredFrames++;
            measuredAudioShorts += sampleCount;
        }
        publishSnapshot();
    }

    boolean copySnapshot(int[] frameOut, int[] sceneOut) {
        synchronized (snapshotLock) {
            if (!snapshotReady) {
                return false;
            }
            if (frameOut != null) {
                System.arraycopy(latestFrame, 0, frameOut, 0,
                        Math.min(frameOut.length, latestFrame.length));
            }
            if (sceneOut != null) {
                System.arraycopy(latestScene, 0, sceneOut, 0,
                        Math.min(sceneOut.length, latestScene.length));
            }
            return true;
        }
    }

    void resume() {
        resumed = true;
        if (!automationPaused) {
            resetMeasurements();
        }
        if (!automationPaused && audioTrack.getState() == AudioTrack.STATE_INITIALIZED) {
            try {
                audioTrack.play();
            } catch (IllegalStateException ex) {
                Log.w(TAG, "AudioTrack play failed", ex);
            }
        }
        wakeRunner();
    }

    void pause() {
        resumed = false;
        setButtons(0);
        pauseAndFlushAudio();
    }

    void setAutomationPaused(boolean paused) {
        automationPaused = paused;
        if (paused) {
            setButtons(0);
            pauseAndFlushAudio();
        } else {
            resetMeasurements();
            if (resumed && audioTrack.getState() == AudioTrack.STATE_INITIALIZED) {
                try {
                    audioTrack.play();
                } catch (IllegalStateException ex) {
                    Log.w(TAG, "AudioTrack play failed", ex);
                }
            }
        }
        wakeRunner();
    }

    private void pauseAndFlushAudio() {
        if (audioTrack.getState() == AudioTrack.STATE_INITIALIZED) {
            try {
                audioTrack.pause();
                audioTrack.flush();
            } catch (IllegalStateException ex) {
                Log.w(TAG, "AudioTrack pause failed", ex);
            }
        }
    }

    String timingSummary() {
        long elapsed = System.nanoTime() - measurementStartedNanos;
        double seconds = elapsed / 1_000_000_000.0;
        double fps = seconds <= 0.0 ? 0.0 : measuredFrames / seconds;
        double audioRate = seconds <= 0.0 ? 0.0 : measuredAudioShorts / 2.0 / seconds;
        return String.format(Locale.US, "emu %.1f fps, audio %.0f Hz", fps, audioRate);
    }

    @Override
    public void close() {
        running = false;
        wakeRunner();
        try {
            emulationThread.join(1500);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        if (audioTrack.getState() == AudioTrack.STATE_INITIALIZED) {
            try {
                audioTrack.stop();
            } catch (IllegalStateException ignored) {
            }
        }
        audioTrack.release();
        synchronized (emulatorLock) {
            emulator.close();
        }
    }

    private void runLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO);
        long nextFrame = System.nanoTime();
        while (running) {
            if (!resumed || automationPaused || !romLoaded) {
                waitForWork();
                nextFrame = System.nanoTime();
                continue;
            }

            int sampleCount;
            synchronized (emulatorLock) {
                if (!romLoaded) {
                    continue;
                }
                sampleCount = emulator.stepFrame(frameScratch, audioScratch);
                emulator.fillSceneData(sceneScratch);
            }
            publishSnapshot();
            measuredFrames++;
            measuredAudioShorts += sampleCount;

            if (sampleCount > 0 && resumed && !automationPaused
                    && audioTrack.getPlayState() == AudioTrack.PLAYSTATE_PLAYING) {
                int written = audioTrack.write(audioScratch, 0, sampleCount, AudioTrack.WRITE_BLOCKING);
                if (written < 0) {
                    Log.w(TAG, "AudioTrack write failed: " + written);
                }
            }

            nextFrame += FRAME_NANOS;
            long now = System.nanoTime();
            if (now - nextFrame > FRAME_NANOS * 3) {
                nextFrame = now;
            }
            sleepUntil(nextFrame);
        }
    }

    private void waitForWork() {
        synchronized (runLock) {
            if (running && (!resumed || automationPaused || !romLoaded)) {
                try {
                    runLock.wait(250);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    private void wakeRunner() {
        synchronized (runLock) {
            runLock.notifyAll();
        }
    }

    private void clearSnapshot() {
        synchronized (snapshotLock) {
            snapshotReady = false;
        }
        resetMeasurements();
    }

    private void resetMeasurements() {
        measuredFrames = 0;
        measuredAudioShorts = 0;
        measurementStartedNanos = System.nanoTime();
    }

    private void publishSnapshot() {
        synchronized (snapshotLock) {
            System.arraycopy(frameScratch, 0, latestFrame, 0, frameScratch.length);
            System.arraycopy(sceneScratch, 0, latestScene, 0, sceneScratch.length);
            snapshotReady = true;
        }
    }

    private static void sleepUntil(long deadlineNanos) {
        while (true) {
            long remaining = deadlineNanos - System.nanoTime();
            if (remaining <= 0) {
                return;
            }
            if (remaining > 2_000_000L) {
                SystemClock.sleep(Math.max(1L, remaining / 1_000_000L - 1L));
            } else {
                Thread.yield();
            }
        }
    }

    private static AudioTrack createAudioTrack() {
        int minBytes = AudioTrack.getMinBufferSize(SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
        int bufferBytes = Math.max(minBytes, SAMPLE_RATE / 5 * 2 * 2);
        AudioAttributes attributes = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_GAME)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build();
        AudioFormat format = new AudioFormat.Builder()
                .setSampleRate(SAMPLE_RATE)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                .build();
        AudioTrack track = new AudioTrack(attributes, format, bufferBytes,
                AudioTrack.MODE_STREAM, AudioManager.AUDIO_SESSION_ID_GENERATE);
        if (track.getState() != AudioTrack.STATE_INITIALIZED) {
            track.release();
            throw new IllegalStateException("Could not initialize game audio");
        }
        return track;
    }
}
