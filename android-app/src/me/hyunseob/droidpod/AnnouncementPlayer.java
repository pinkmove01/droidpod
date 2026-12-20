package me.hyunseob.droidpod;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.util.Log;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Plays the passenger announcement. By default it plays the bundled studio
 * voice MP3s (departure and arrival); when the owner turns the bundled voice
 * off, it falls back to the bundled "띠리링~" chime, a short pause, and the
 * text through Android's Korean TextToSpeech.
 *
 * <p>Everything goes out as media speech audio so it follows the car's
 * Bluetooth speaker. One playback runs at a time: a new announcement stops
 * whatever was still playing, and the MediaPlayer and TextToSpeech are
 * released as soon as the clip or the speech ends, so nothing is left holding
 * the audio engine.
 */
final class AnnouncementPlayer {
    private AnnouncementPlayer() {
    }

    private static final String TAG = "DroidPod";
    /** How long to wait after the chime finishes before the voice starts. */
    static final long CHIME_GAP_MS = 300L;
    private static final float VOLUME = 1.0f;

    /** The part that touches Android; the tests swap in their own. */
    interface Engine {
        void play(Context ctx, String text, Runnable onFinished);

        /** Plays a bundled raw resource (passenger_announcement or passenger_arrival). */
        void playBundled(Context ctx, int rawResId, Runnable onFinished);

        void stop();
    }

    private static final Engine ANDROID = new AndroidEngine();
    private static volatile Engine engine = ANDROID;

    static void play(Context ctx, String text, Runnable onFinished) {
        if (ctx == null || text == null || text.isEmpty()) {
            if (onFinished != null) onFinished.run();
            return;
        }
        engine.play(ctx.getApplicationContext(), text, onFinished);
    }

    /** Plays the bundled departure voice MP3. */
    static void playBundledDeparture(Context ctx, Runnable onFinished) {
        playBundled(ctx, R.raw.passenger_announcement, onFinished);
    }

    /** Plays the bundled arrival (하차 안내) voice MP3. */
    static void playBundledArrival(Context ctx, Runnable onFinished) {
        playBundled(ctx, R.raw.passenger_arrival, onFinished);
    }

    /** Plays one bundled voice MP3 as media speech audio. */
    static void playBundled(Context ctx, int rawResId, Runnable onFinished) {
        if (ctx == null || rawResId == 0) {
            if (onFinished != null) onFinished.run();
            return;
        }
        engine.playBundled(ctx.getApplicationContext(), rawResId, onFinished);
    }

    /** Stops whatever is playing or waiting to play. */
    static void stop() {
        engine.stop();
    }

    /** Puts the test engine back with null; only tests call this. */
    static void setEngineForTest(Engine testEngine) {
        engine = testEngine == null ? ANDROID : testEngine;
    }

    /** The real MediaPlayer playback: bundled MP3s, or the chime + TextToSpeech fallback. */
    static final class AndroidEngine implements Engine {
        private final Handler main = new Handler(Looper.getMainLooper());
        private final AtomicLong seq = new AtomicLong();
        private final AtomicBoolean speaking = new AtomicBoolean(false);
        private volatile MediaPlayer player;
        private volatile TextToSpeech tts;

        private static final AudioAttributes CHIME_ATTRS = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build();
        private static final AudioAttributes SPEECH_ATTRS = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build();

        @Override
        public void play(final Context ctx, final String text, final Runnable onFinished) {
            final long id = seq.incrementAndGet();
            final AtomicBoolean done = new AtomicBoolean(false);
            final Runnable finish = () -> {
                if (done.compareAndSet(false, true)) finish(id, onFinished);
            };
            main.post(() -> {
                if (seq.get() != id) return;
                stopLocked();
                speaking.set(true);
                MediaPlayer mp = null;
                try {
                    mp = MediaPlayer.create(ctx, R.raw.announcement_chime, CHIME_ATTRS, 0);
                } catch (RuntimeException e) {
                    mp = null;
                }
                if (mp == null) {
                    Log.i(TAG, "announcement chime unavailable, speaking directly");
                    speak(ctx, text, finish);
                    return;
                }
                final MediaPlayer started = mp;
                player = started;
                started.setOnCompletionListener(p -> {
                    releasePlayer();
                    main.postDelayed(() -> speak(ctx, text, finish), CHIME_GAP_MS);
                });
                started.setOnErrorListener((p, what, extra) -> {
                    releasePlayer();
                    speak(ctx, text, finish);
                    return true;
                });
                try {
                    started.start();
                } catch (RuntimeException e) {
                    releasePlayer();
                    speak(ctx, text, finish);
                }
            });
        }

        @Override
        public void playBundled(final Context ctx, final int rawResId, final Runnable onFinished) {
            final long id = seq.incrementAndGet();
            final AtomicBoolean done = new AtomicBoolean(false);
            final Runnable finish = () -> {
                if (done.compareAndSet(false, true)) finish(id, onFinished);
            };
            main.post(() -> {
                if (seq.get() != id) return;
                stopLocked();
                speaking.set(true);
                MediaPlayer mp = null;
                try {
                    mp = MediaPlayer.create(ctx, rawResId, SPEECH_ATTRS, 0);
                } catch (RuntimeException e) {
                    mp = null;
                }
                if (mp == null) {
                    Log.i(TAG, "announcement voice file unavailable");
                    finish.run();
                    return;
                }
                final MediaPlayer started = mp;
                player = started;
                started.setOnCompletionListener(p -> {
                    releasePlayer();
                    finish.run();
                });
                started.setOnErrorListener((p, what, extra) -> {
                    releasePlayer();
                    finish.run();
                    return true;
                });
                try {
                    started.start();
                } catch (RuntimeException e) {
                    releasePlayer();
                    finish.run();
                }
            });
        }

        private void speak(final Context ctx, final String text, final Runnable finish) {
            if (!speaking.get()) return;
            final TextToSpeech[] holder = new TextToSpeech[1];
            TextToSpeech created;
            try {
                created = new TextToSpeech(ctx, status -> {
                    TextToSpeech t = holder[0];
                    if (status != TextToSpeech.SUCCESS || t == null || !speaking.get()) {
                        finish.run();
                        return;
                    }
                    tts = t;
                    try {
                        t.setAudioAttributes(SPEECH_ATTRS);
                        int lang = t.setLanguage(Locale.KOREAN);
                        if (lang == TextToSpeech.LANG_MISSING_DATA || lang == TextToSpeech.LANG_NOT_SUPPORTED) {
                            int fallback = t.setLanguage(Locale.getDefault());
                            if (fallback == TextToSpeech.LANG_MISSING_DATA
                                    || fallback == TextToSpeech.LANG_NOT_SUPPORTED) {
                                Log.i(TAG, "announcement tts language unavailable");
                                finish.run();
                                return;
                            }
                        }
                        t.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                            @Override
                            public void onStart(String utteranceId) {
                            }

                            @Override
                            public void onDone(String utteranceId) {
                                finish.run();
                            }

                            @Override
                            @SuppressWarnings("deprecation")
                            public void onError(String utteranceId) {
                                finish.run();
                            }

                            @Override
                            public void onError(String utteranceId, int errorCode) {
                                finish.run();
                            }
                        });
                        int r = t.speak(text, TextToSpeech.QUEUE_FLUSH, null, "droidpod-announcement-" + seq.get());
                        if (r != TextToSpeech.SUCCESS) finish.run();
                    } catch (RuntimeException e) {
                        Log.i(TAG, "announcement tts failed");
                        finish.run();
                    }
                });
            } catch (RuntimeException e) {
                created = null;
            }
            holder[0] = created;
            if (created == null) finish.run();
        }

        private void finish(long id, Runnable onFinished) {
            main.post(() -> {
                if (seq.get() != id) return;
                speaking.set(false);
                releasePlayer();
                shutdownTts();
                Log.i(TAG, "announcement done");
                if (onFinished != null) onFinished.run();
            });
        }

        @Override
        public void stop() {
            seq.incrementAndGet();
            speaking.set(false);
            main.post(this::stopLocked);
        }

        private void stopLocked() {
            releasePlayer();
            shutdownTts();
        }

        private void releasePlayer() {
            MediaPlayer mp = player;
            player = null;
            if (mp == null) return;
            try {
                mp.setOnCompletionListener(null);
                mp.setOnErrorListener(null);
                if (mp.isPlaying()) mp.stop();
            } catch (RuntimeException ignored) {
            }
            try {
                mp.release();
            } catch (RuntimeException ignored) {
            }
        }

        private void shutdownTts() {
            TextToSpeech t = tts;
            tts = null;
            if (t == null) return;
            try {
                t.setOnUtteranceProgressListener(null);
                t.stop();
            } catch (RuntimeException ignored) {
            }
            try {
                t.shutdown();
            } catch (RuntimeException ignored) {
            }
        }
    }
}
