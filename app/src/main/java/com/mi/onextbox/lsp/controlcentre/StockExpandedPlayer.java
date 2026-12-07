package com.mi.onextbox.lsp.controlcentre;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.Log;
import android.view.HapticFeedbackConstants;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;
import java.lang.reflect.Field;
import java.util.List;
import java.util.Locale;

/**
 * The page rail's media panel built from the stock expanded media player's own layout (the page of the stock
 * full-screen media dialog: artwork, title, progress, buttons, volume and the media output button), bound
 * here to the active media session. The stock dialog itself lives in a separate window and cannot be hosted,
 * so its layout is inflated from SystemUI's resources and filled in the same way.
 */
final class StockExpandedPlayer extends FrameLayout {
    private static final long TICK_MS = 500;
    /** Height over width of the stock expanded card (1990 x 1104 px on the reference device). */
    static final float ASPECT = 1990f / 1104f;
    private static String layoutName;
    private static boolean searched;

    private final View page;
    private final MediaSessionManager sessions;
    private final AudioManager audio;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ImageView photo;
    private final TextView title, text, tip, time, allTime;
    private final ProgressBar progress;
    private final SeekBar volume;
    private final View favorite, previous, play, next, lyric, output;
    private MediaController controller;
    private PlaybackState.CustomAction leftCustom, rightCustom;
    private boolean listening, scrubbing;

    private final MediaController.Callback callback = new MediaController.Callback() {
        @Override public void onMetadataChanged(MediaMetadata metadata) { bind(); }
        @Override public void onPlaybackStateChanged(PlaybackState state) { bind(); }
        @Override public void onSessionDestroyed() { pickController(); }
        @Override public void onAudioInfoChanged(MediaController.PlaybackInfo info) { bindVolume(); }
    };
    private final MediaSessionManager.OnActiveSessionsChangedListener sessionsChanged = list -> pickController();
    private final Runnable ticker = this::tick;

    /** Inflates the stock page; null when SystemUI has no such layout. */
    static StockExpandedPlayer create(Context context) {
        View page = inflatePage(context);
        return page == null ? null : new StockExpandedPlayer(context, page);
    }

    private StockExpandedPlayer(Context context, View page) {
        super(context);
        this.page = page;
        sessions = context.getSystemService(MediaSessionManager.class);
        audio = context.getSystemService(AudioManager.class);
        float density = getResources().getDisplayMetrics().density;
        // Our own container gets the card shape; the stock views inside keep their own drawing.
        GradientDrawable card = new GradientDrawable();
        card.setColor(0x8c2c2c30);
        card.setCornerRadius(36 * density);
        card.setStroke(Math.max(1, Math.round(density / 2)), 0x26ffffff);
        setBackground(card);
        setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), 36 * density);
            }
        });
        setClipToOutline(true);
        addView(page, new LayoutParams(-1, -1));

        photo = find("oplus_media_panel_container_photo") instanceof ImageView image ? image : null;
        title = text("oplus_media_panel_container_title");
        text = text("oplus_media_panel_container_text");
        tip = text("oplus_media_panel_container_default_tip");
        time = text("oplus_media_panel_container_time");
        allTime = text("oplus_media_panel_container_all_time");
        progress = find("oplus_media_panel_container_progress") instanceof ProgressBar bar ? bar : null;
        volume = find("oplus_media_panel_volume_container_progress") instanceof SeekBar bar ? bar : null;
        favorite = find("oplus_media_panel_container_favorite");
        previous = find("oplus_media_panel_container_action_pre");
        play = find("oplus_media_panel_container_action_play_or_pause");
        next = find("oplus_media_panel_container_action_next");
        lyric = find("oplus_media_panel_container_lyric");
        output = find("oplus_media_panel_ll_output_switch");
        View dots = find("oplus_dot_animation");
        if (dots != null) dots.setVisibility(GONE);
        View blur = find("oplus_media_panel_container_photo_blur_overlay_parent");
        if (blur != null) blur.setVisibility(GONE);
        if (photo != null) photo.setScaleType(ImageView.ScaleType.CENTER_CROP);

        setIcon(previous, new Glyph(Glyph.PREVIOUS));
        setIcon(next, new Glyph(Glyph.NEXT));
        click(previous, () -> controller.getTransportControls().skipToPrevious());
        click(next, () -> controller.getTransportControls().skipToNext());
        click(play, () -> {
            if (playing()) controller.getTransportControls().pause();
            else controller.getTransportControls().play();
        });
        click(favorite, () -> {
            if (leftCustom != null) controller.getTransportControls().sendCustomAction(leftCustom, null);
        });
        click(lyric, () -> {
            if (rightCustom != null) controller.getTransportControls().sendCustomAction(rightCustom, null);
        });
        if (photo != null) photo.setOnClickListener(view -> {
            try {
                PendingIntent open = controller != null ? controller.getSessionActivity() : null;
                if (open != null) open.send();
            } catch (PendingIntent.CanceledException | RuntimeException ignored) {
                // The app closed its session activity.
            }
        });
        if (output != null) {
            output.setClickable(true);
            output.setOnClickListener(view -> openOutput());
        }
        if (progress instanceof SeekBar seek) {
            seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
                    if (fromUser && time != null) time.setText(clock(value));
                }
                @Override public void onStartTrackingTouch(SeekBar bar) { scrubbing = true; }
                @Override public void onStopTrackingTouch(SeekBar bar) {
                    scrubbing = false;
                    if (controller != null) controller.getTransportControls().seekTo(bar.getProgress());
                }
            });
        }
        if (volume != null) {
            volume.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
                    if (fromUser) setVolume(value / (float) Math.max(1, bar.getMax()));
                }
                @Override public void onStartTrackingTouch(SeekBar bar) { }
                @Override public void onStopTrackingTouch(SeekBar bar) { }
            });
        }
        bind();
    }

    /** Height for a card {@code width} wide, like the stock card. */
    int preferredHeight(int width) { return Math.round(width * ASPECT); }

    private View find(String name) {
        int id = getResources().getIdentifier(name, "id", "com.android.systemui");
        return id == 0 ? null : page.findViewById(id);
    }

    private TextView text(String name) { return find(name) instanceof TextView view ? view : null; }

    private static void setIcon(View button, Drawable icon) {
        if (button instanceof ImageView image) image.setImageDrawable(icon);
    }

    private void click(View button, Runnable action) {
        if (button == null) return;
        button.setClickable(true);
        button.setOnClickListener(view -> {
            if (controller == null) return;
            view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
            try {
                action.run();
            } catch (RuntimeException error) {
                Log.w(ControlCentreModule.TAG, "Rail media: action failed", error);
            }
        });
    }

    // ---- Finding the stock layout ----

    private static View inflatePage(Context context) {
        LayoutInflater inflater = LayoutInflater.from(context);
        FrameLayout parent = new FrameLayout(context);
        if (searched && layoutName == null) return null;
        if (layoutName != null) return inflate(context, inflater, parent, layoutName);
        searched = true;
        for (String owner : new String[]{"com.android.systemui.res.R$layout", "com.android.systemui.R$layout"}) {
            Class<?> layouts;
            try {
                layouts = Class.forName(owner, false, context.getClassLoader());
            } catch (ClassNotFoundException | LinkageError missing) {
                continue;
            }
            for (Field field : layouts.getFields()) {
                String name = field.getName();
                if (!name.contains("media")) continue;
                View page = inflate(context, inflater, parent, name);
                if (page != null && isExpandedPage(context, page)) {
                    layoutName = name;
                    diag("stock expanded page layout = " + name);
                    return page;
                }
            }
        }
        // Release builds of SystemUI drop their R classes, so walk the layout resource ids themselves.
        for (String name : mediaLayoutNames(context)) {
            View page = inflate(context, inflater, parent, name);
            if (page != null && isExpandedPage(context, page)) {
                layoutName = name;
                diag("stock expanded page layout = " + name + " (from resource ids)");
                return page;
            }
        }
        diag("no stock expanded page layout found");
        return null;
    }

    /** Names of the app's layouts with "media" in them, found by walking resource ids. */
    private static java.util.List<String> mediaLayoutNames(Context context) {
        java.util.List<String> names = new java.util.ArrayList<>();
        android.content.res.Resources resources = context.getResources();
        int layoutType = -1;
        for (int type = 1; type < 0x60 && layoutType < 0; type++) {
            for (int entry = 0; entry < 4; entry++) {
                try {
                    if ("layout".equals(resources.getResourceTypeName(0x7f000000 | type << 16 | entry))) {
                        layoutType = type;
                    }
                    break;
                } catch (android.content.res.Resources.NotFoundException missing) {
                    // try the next entry of this type
                }
            }
        }
        if (layoutType < 0) {
            diag("no layout resource type found");
            return names;
        }
        int misses = 0, all = 0;
        // Shrunk release builds leave holes in the id range, so keep going well past a gap.
        for (int entry = 0; entry < 0x3000 && misses < 1500; entry++) {
            try {
                String name = resources.getResourceEntryName(0x7f000000 | layoutType << 16 | entry);
                misses = 0;
                all++;
                if (name.contains("media") || name.contains("detail") || name.contains("music")) names.add(name);
            } catch (android.content.res.Resources.NotFoundException missing) {
                misses++;
            }
        }
        diag("layouts scanned: " + all + ", with media: " + names);
        return names;
    }

    private static View inflate(Context context, LayoutInflater inflater, ViewGroup parent, String name) {
        int id = context.getResources().getIdentifier(name, "layout", "com.android.systemui");
        if (id == 0) return null;
        try {
            return inflater.inflate(id, parent, false);
        } catch (RuntimeException | LinkageError unusable) {
            return null;
        }
    }

    private static boolean isExpandedPage(Context context, View page) {
        var resources = context.getResources();
        int photo = resources.getIdentifier("oplus_media_panel_container_photo", "id", "com.android.systemui");
        int output = resources.getIdentifier("oplus_media_panel_ll_output_switch", "id", "com.android.systemui");
        int volume = resources.getIdentifier("oplus_media_panel_volume_container_progress", "id", "com.android.systemui");
        return photo != 0 && output != 0 && volume != 0 && page.findViewById(photo) != null
                && page.findViewById(output) != null && page.findViewById(volume) != null;
    }

    private static void diag(String message) {
        com.mi.onextbox.lsp.compat.ModernHookRuntime.INSTANCE.log(Log.INFO, ControlCentreModule.TAG,
                "Rail media: " + message, null);
    }

    // ---- Media session ----

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        setListening(true);
    }

    @Override protected void onDetachedFromWindow() {
        setListening(false);
        super.onDetachedFromWindow();
    }

    @Override public void onVisibilityAggregated(boolean visible) {
        super.onVisibilityAggregated(visible);
        if (visible) tick();
    }

    private void setListening(boolean on) {
        if (listening == on || sessions == null) return;
        listening = on;
        try {
            if (on) {
                sessions.addOnActiveSessionsChangedListener(sessionsChanged, null, handler);
                pickController();
            } else {
                sessions.removeOnActiveSessionsChangedListener(sessionsChanged);
                setController(null);
            }
        } catch (RuntimeException error) {
            Log.w(ControlCentreModule.TAG, "Rail media: no media sessions", error);
        }
    }

    private void pickController() {
        if (!listening) return;
        MediaController best = null;
        try {
            List<MediaController> active = sessions.getActiveSessions(null);
            for (MediaController candidate : active) {
                PlaybackState state = candidate.getPlaybackState();
                if (state != null && state.getState() == PlaybackState.STATE_PLAYING) {
                    best = candidate;
                    break;
                }
                if (best == null) best = candidate;
            }
        } catch (RuntimeException error) {
            Log.w(ControlCentreModule.TAG, "Rail media: unable to read sessions", error);
        }
        if (best != null && controller != null && best.getSessionToken().equals(controller.getSessionToken())) return;
        setController(best);
    }

    private void setController(MediaController next) {
        if (controller != null) controller.unregisterCallback(callback);
        controller = next;
        if (controller != null) controller.registerCallback(callback, handler);
        bind();
    }

    private boolean playing() {
        PlaybackState state = controller != null ? controller.getPlaybackState() : null;
        return state != null && (state.getState() == PlaybackState.STATE_PLAYING
                || state.getState() == PlaybackState.STATE_BUFFERING);
    }

    private long duration() {
        MediaMetadata metadata = controller != null ? controller.getMetadata() : null;
        return metadata != null ? Math.max(0, metadata.getLong(MediaMetadata.METADATA_KEY_DURATION)) : 0;
    }

    private long position() {
        PlaybackState state = controller != null ? controller.getPlaybackState() : null;
        if (state == null) return 0;
        long position = state.getPosition();
        if (state.getState() == PlaybackState.STATE_PLAYING) {
            position += (long) ((SystemClock.elapsedRealtime() - state.getLastPositionUpdateTime())
                    * state.getPlaybackSpeed());
        }
        long duration = duration();
        return Math.max(0, duration > 0 ? Math.min(duration, position) : position);
    }

    private void bind() {
        MediaMetadata metadata = controller != null ? controller.getMetadata() : null;
        CharSequence song = null, artist = null;
        Bitmap art = null;
        if (metadata != null) {
            art = metadata.getBitmap(MediaMetadata.METADATA_KEY_ART);
            if (art == null) art = metadata.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
            if (art == null) art = metadata.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON);
            song = metadata.getText(MediaMetadata.METADATA_KEY_TITLE);
            if (TextUtils.isEmpty(song)) song = metadata.getText(MediaMetadata.METADATA_KEY_DISPLAY_TITLE);
            artist = metadata.getText(MediaMetadata.METADATA_KEY_ARTIST);
            if (TextUtils.isEmpty(artist)) artist = metadata.getText(MediaMetadata.METADATA_KEY_ALBUM_ARTIST);
        }
        if (photo != null) photo.setImageBitmap(art);
        if (title != null) {
            title.setText(song != null ? song : notPlaying());
            title.setSelected(true);
        }
        if (text != null) text.setText(artist);
        if (tip != null) tip.setVisibility(GONE);
        setIcon(play, new Glyph(playing() ? Glyph.PAUSE : Glyph.PLAY));
        readActions();
        long duration = duration();
        if (progress != null) progress.setMax((int) Math.min(Integer.MAX_VALUE, Math.max(1, duration)));
        if (allTime != null) allTime.setText(clock(duration));
        bindVolume();
        tick();
    }

    /** The app's own buttons (like, repeat…) take the stock favourite and lyric places. */
    private void readActions() {
        leftCustom = rightCustom = null;
        PlaybackState state = controller != null ? controller.getPlaybackState() : null;
        List<PlaybackState.CustomAction> custom = state != null ? state.getCustomActions() : null;
        Context app = null;
        try {
            if (controller != null) app = getContext().createPackageContext(controller.getPackageName(), 0);
        } catch (Exception missing) {
            app = null;
        }
        if (custom != null && !custom.isEmpty()) leftCustom = custom.get(0);
        if (custom != null && custom.size() > 1) rightCustom = custom.get(1);
        setIcon(favorite, icon(app, leftCustom));
        setIcon(lyric, icon(app, rightCustom));
        if (favorite != null) favorite.setVisibility(leftCustom != null ? VISIBLE : INVISIBLE);
        if (lyric != null) lyric.setVisibility(rightCustom != null ? VISIBLE : INVISIBLE);
    }

    private static Drawable icon(Context app, PlaybackState.CustomAction action) {
        if (app == null || action == null || action.getIcon() == 0) return null;
        try {
            Drawable icon = app.getDrawable(action.getIcon());
            if (icon == null) return null;
            icon = icon.mutate();
            icon.setTint(Color.WHITE);
            return icon;
        } catch (RuntimeException missing) {
            return null;
        }
    }

    private void bindVolume() {
        if (volume == null) return;
        MediaController.PlaybackInfo info = controller != null ? controller.getPlaybackInfo() : null;
        int max, current;
        if (info != null && info.getPlaybackType() == MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE) {
            max = info.getMaxVolume();
            current = info.getCurrentVolume();
        } else {
            max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            current = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
        }
        volume.setMax(1000);
        volume.setProgress(max > 0 ? Math.round(1000f * current / max) : 0);
    }

    private void setVolume(float fraction) {
        MediaController.PlaybackInfo info = controller != null ? controller.getPlaybackInfo() : null;
        try {
            if (info != null && info.getPlaybackType() == MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE) {
                controller.setVolumeTo(Math.round(fraction * info.getMaxVolume()), 0);
            } else {
                int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, Math.round(fraction * max), 0);
            }
        } catch (RuntimeException error) {
            Log.w(ControlCentreModule.TAG, "Rail media: unable to set volume", error);
        }
    }

    private void tick() {
        handler.removeCallbacks(ticker);
        long position = position();
        if (!scrubbing) {
            if (progress != null) progress.setProgress((int) Math.min(Integer.MAX_VALUE, position));
            if (time != null) time.setText(clock(position));
        }
        if (listening && playing() && isShown()) handler.postDelayed(ticker, TICK_MS);
    }

    private static String clock(long millis) {
        long seconds = Math.max(0, millis / 1000);
        return String.format(Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60);
    }

    private CharSequence notPlaying() {
        boolean ko = "ko".equals(getResources().getConfiguration().getLocales().get(0).getLanguage());
        return ko ? "재생 중인 미디어 없음" : "Not playing";
    }

    private void openOutput() {
        String packageName = controller != null ? controller.getPackageName() : getContext().getPackageName();
        try {
            Intent intent = new Intent("com.android.systemui.action.LAUNCH_MEDIA_OUTPUT_DIALOG")
                    .setPackage("com.android.systemui")
                    .putExtra("package_name", packageName);
            if (controller != null) intent.putExtra("key_media_session_token", controller.getSessionToken());
            getContext().sendBroadcast(intent);
        } catch (RuntimeException error) {
            Log.w(ControlCentreModule.TAG, "Rail media: unable to open media output", error);
        }
    }

    void release() {
        setListening(false);
        handler.removeCallbacksAndMessages(null);
    }

    /** White transport glyphs for the stock buttons, which the stock binder would otherwise fill in. */
    private static final class Glyph extends Drawable {
        static final int PLAY = 0, PAUSE = 1, PREVIOUS = 2, NEXT = 3;
        private final int kind;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final RectF rect = new RectF();

        Glyph(int kind) {
            this.kind = kind;
            paint.setColor(Color.WHITE);
        }

        @Override public void draw(Canvas canvas) {
            float cx = getBounds().exactCenterX(), cy = getBounds().exactCenterY();
            float s = Math.min(getBounds().width(), getBounds().height()) * .22f;
            path.reset();
            switch (kind) {
                case PLAY -> {
                    path.moveTo(cx - s * .6f, cy - s);
                    path.lineTo(cx + s, cy);
                    path.lineTo(cx - s * .6f, cy + s);
                    path.close();
                    canvas.drawPath(path, paint);
                }
                case PAUSE -> {
                    float w = s * .38f, gap = s * .3f;
                    rect.set(cx - gap - w, cy - s, cx - gap, cy + s);
                    canvas.drawRoundRect(rect, w / 3, w / 3, paint);
                    rect.set(cx + gap, cy - s, cx + gap + w, cy + s);
                    canvas.drawRoundRect(rect, w / 3, w / 3, paint);
                }
                default -> {
                    float d = kind == NEXT ? 1 : -1, t = s * .8f;
                    path.moveTo(cx - d * t * .7f, cy - t);
                    path.lineTo(cx + d * t * .7f, cy);
                    path.lineTo(cx - d * t * .7f, cy + t);
                    path.close();
                    canvas.drawPath(path, paint);
                    float bar = cx + d * t * .85f, w = t * .28f;
                    rect.set(Math.min(bar, bar + d * w), cy - t, Math.max(bar, bar + d * w), cy + t);
                    canvas.drawRoundRect(rect, w / 3, w / 3, paint);
                }
            }
        }

        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
