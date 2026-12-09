package com.mi.onextbox.lsp.controlcentre;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.Log;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import java.util.List;

/**
 * The page rail's media panel: an expanded player like the stock full-screen one (large artwork, title and
 * artist, progress, the app's own extra buttons around previous/play/next, media volume and the media output
 * button). The stock expanded player is a separate window that cannot live in a panel, so this one is drawn
 * here over the active media session.
 */
final class RailExpandedPlayer extends View {
    private static final long TICK_MS = 500;

    private final MediaSessionManager sessions;
    private final AudioManager audio;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final float dp;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint title = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint subtitle = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint small = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF card = new RectF(), art = new RectF(), rect = new RectF();
    private final Matrix matrix = new Matrix();

    private MediaController controller;
    private Bitmap artwork;
    private BitmapShader artShader;
    private CharSequence songTitle, songArtist;
    private Drawable leftAction, rightAction;
    private PlaybackState.CustomAction leftCustom, rightCustom;
    private boolean listening;

    // Touch targets, laid out in onDraw.
    private float progressY, controlsY, volumeY, outputY, contentLeft, contentRight;
    private int touchTarget = -1;
    private float scrubFraction = -1, volumeFraction = -1;

    private static final int TARGET_ART = 0, TARGET_PROGRESS = 1, TARGET_LEFT = 2, TARGET_PREVIOUS = 3,
            TARGET_PLAY = 4, TARGET_NEXT = 5, TARGET_RIGHT = 6, TARGET_VOLUME = 7, TARGET_OUTPUT = 8;

    private final MediaController.Callback callback = new MediaController.Callback() {
        @Override public void onMetadataChanged(MediaMetadata metadata) { readMetadata(); }
        @Override public void onPlaybackStateChanged(PlaybackState state) { readActions(); invalidate(); tick(); }
        @Override public void onSessionDestroyed() { pickController(); }
        @Override public void onAudioInfoChanged(MediaController.PlaybackInfo info) { invalidate(); }
    };
    private final MediaSessionManager.OnActiveSessionsChangedListener sessionsChanged = list -> pickController();
    private final Runnable ticker = this::tick;
    // While nothing plays here, look now and then for another app that started playing.
    private final Runnable repick = () -> {
        pickController();
        tick();
    };

    RailExpandedPlayer(Context context) {
        super(context);
        dp = getResources().getDisplayMetrics().density;
        sessions = context.getSystemService(MediaSessionManager.class);
        audio = context.getSystemService(AudioManager.class);
        title.setColor(Color.WHITE);
        title.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        title.setTextSize(24 * getResources().getDisplayMetrics().scaledDensity);
        title.setTextAlign(Paint.Align.CENTER);
        subtitle.setColor(0x99ffffff);
        subtitle.setTextSize(16 * getResources().getDisplayMetrics().scaledDensity);
        subtitle.setTextAlign(Paint.Align.CENTER);
        small.setColor(0x66ffffff);
        small.setTextSize(13 * getResources().getDisplayMetrics().scaledDensity);
    }

    /** Height the player wants for a panel {@code width} wide. */
    /** Card height over width, measured on the stock expanded player. */
    private static final float CARD_RATIO = 1.82f;

    int preferredHeight(int width) { return Math.round(width * CARD_RATIO); }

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
        if (visible) {
            // Another app may have started playing while the panel was hidden: follow it, like the stock player.
            pickController();
            tick();
        }
    }

    void setListening(boolean on) {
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
            // The app that is playing wins (the current one if it still plays); otherwise keep the current one.
            MediaController current = null, first = null;
            for (MediaController candidate : active) {
                if (first == null) first = candidate;
                boolean same = controller != null && candidate.getSessionToken().equals(controller.getSessionToken());
                if (same) current = candidate;
                PlaybackState state = candidate.getPlaybackState();
                if (state != null && state.getState() == PlaybackState.STATE_PLAYING && (best == null || same)) {
                    best = candidate;
                }
            }
            if (best == null) best = current != null ? current : first;
        } catch (RuntimeException error) {
            Log.w(ControlCentreModule.TAG, "Rail media: unable to read sessions", error);
        }
        if (best != null && controller != null && best.getSessionToken().equals(controller.getSessionToken())) return;
        setController(best);
    }

    private Drawable appIcon;
    private String appIconPackage;
    private final Path badgeClip = new Path();

    /** The playing app's icon in the artwork's top right corner, like the stock badge. */
    private void drawAppBadge(Canvas canvas) {
        String packageName = controller != null ? controller.getPackageName() : null;
        if (packageName == null) return;
        if (!packageName.equals(appIconPackage)) {
            appIconPackage = packageName;
            try {
                appIcon = getContext().getPackageManager().getApplicationIcon(packageName);
            } catch (android.content.pm.PackageManager.NameNotFoundException | RuntimeException missing) {
                appIcon = null;
            }
        }
        if (appIcon == null) return;
        float size = 30 * dp, inset = 14 * dp;
        float left = art.right - inset - size, top = art.top + inset;
        canvas.save();
        badgeClip.reset();
        badgeClip.addRoundRect(left, top, left + size, top + size, 8 * dp, 8 * dp, Path.Direction.CW);
        canvas.clipPath(badgeClip);
        appIcon.setBounds(Math.round(left), Math.round(top), Math.round(left + size), Math.round(top + size));
        appIcon.setAlpha(255);
        appIcon.draw(canvas);
        canvas.restore();
    }

    private void setController(MediaController next) {
        if (controller != null) controller.unregisterCallback(callback);
        controller = next;
        if (controller != null) controller.registerCallback(callback, handler);
        readMetadata();
        readActions();
        tick();
    }

    private void readMetadata() {
        MediaMetadata metadata = controller != null ? controller.getMetadata() : null;
        Bitmap bitmap = null;
        if (metadata != null) {
            bitmap = metadata.getBitmap(MediaMetadata.METADATA_KEY_ART);
            if (bitmap == null) bitmap = metadata.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
            if (bitmap == null) bitmap = metadata.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON);
            songTitle = metadata.getText(MediaMetadata.METADATA_KEY_TITLE);
            if (TextUtils.isEmpty(songTitle)) songTitle = metadata.getText(MediaMetadata.METADATA_KEY_DISPLAY_TITLE);
            songArtist = metadata.getText(MediaMetadata.METADATA_KEY_ARTIST);
            if (TextUtils.isEmpty(songArtist)) songArtist = metadata.getText(MediaMetadata.METADATA_KEY_ALBUM_ARTIST);
        } else {
            songTitle = null;
            songArtist = null;
        }
        if (bitmap != sourceArtwork) {
            sourceArtwork = bitmap;
            artwork = bitmap != null ? withoutBars(bitmap) : null;
            artShader = artwork != null ? new BitmapShader(artwork, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) : null;
        }
        invalidate();
    }

    /** The app's own buttons (like, repeat, shuffle…) go left and right of the transport buttons. */
    private Bitmap sourceArtwork;

    /**
     * Video thumbnails (YouTube and the like) often carry black bars above and below the picture. Cut them off,
     * so the picture itself fills the top of the card and fades out like the stock one.
     */
    private static Bitmap withoutBars(Bitmap bitmap) {
        try {
            Bitmap readable = bitmap.getConfig() == Bitmap.Config.HARDWARE
                    ? bitmap.copy(Bitmap.Config.ARGB_8888, false) : bitmap;
            if (readable == null) return bitmap;
            int width = readable.getWidth(), height = readable.getHeight();
            int top = 0, bottom = height;
            while (top < height / 4 && darkRow(readable, top, width)) top++;
            while (bottom > height * 3 / 4 && darkRow(readable, bottom - 1, width)) bottom--;
            if (top < 2 && height - bottom < 2) return readable;
            return Bitmap.createBitmap(readable, 0, top, width, bottom - top);
        } catch (RuntimeException unreadable) {
            return bitmap;
        }
    }

    private static boolean darkRow(Bitmap bitmap, int y, int width) {
        for (int i = 0; i < 16; i++) {
            int color = bitmap.getPixel(Math.min(width - 1, (int) ((i + .5f) * width / 16)), y);
            if (Color.red(color) + Color.green(color) + Color.blue(color) > 3 * 24 || Color.alpha(color) < 200) {
                return false;
            }
        }
        return true;
    }

    private void readActions() {
        leftCustom = rightCustom = null;
        leftAction = rightAction = null;
        PlaybackState state = controller != null ? controller.getPlaybackState() : null;
        if (state == null) return;
        List<PlaybackState.CustomAction> custom = state.getCustomActions();
        if (custom == null || custom.isEmpty()) return;
        Context app = appContext();
        leftCustom = custom.get(0);
        leftAction = icon(app, leftCustom);
        if (custom.size() > 1) {
            rightCustom = custom.get(1);
            rightAction = icon(app, rightCustom);
        }
    }

    private Context appContext() {
        try {
            return getContext().createPackageContext(controller.getPackageName(), 0);
        } catch (Exception missing) {
            return null;
        }
    }

    private static Drawable icon(Context app, PlaybackState.CustomAction action) {
        if (app == null || action.getIcon() == 0) return null;
        try {
            Drawable icon = app.getDrawable(action.getIcon());
            if (icon != null) icon = icon.mutate();
            if (icon != null) icon.setTint(Color.WHITE);
            return icon;
        } catch (RuntimeException missing) {
            return null;
        }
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

    private void tick() {
        handler.removeCallbacks(ticker);
        handler.removeCallbacks(repick);
        invalidate();
        if (listening && playing() && isShown()) handler.postDelayed(ticker, TICK_MS);
        else if (listening && isShown()) handler.postDelayed(repick, 1500);
    }

    private float volume() {
        if (volumeFraction >= 0) return volumeFraction;
        MediaController.PlaybackInfo info = controller != null ? controller.getPlaybackInfo() : null;
        if (info != null && info.getPlaybackType() == MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE) {
            return info.getMaxVolume() > 0 ? info.getCurrentVolume() / (float) info.getMaxVolume() : 0;
        }
        int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        return max > 0 ? audio.getStreamVolume(AudioManager.STREAM_MUSIC) / (float) max : 0;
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

    // ---- Drawing ----

    @Override protected void onDraw(Canvas canvas) {
        int width = getWidth(), height = getHeight();
        if (width == 0 || height == 0) return;
        float radius = 34 * dp;
        float cardHeight = Math.min(height, preferredHeight(width));
        float top = (height - cardHeight) / 2;
        card.set(0, top, width, top + cardHeight);
        // Like the stock expanded player: the artwork fills the card's full width from its top edge, and the
        // controls are spaced in the rest.
        // Positions are fractions of the card width, as measured on the stock expanded player.
        u = cardHeight / CARD_RATIO;
        // The picture runs a little past the title and fades out into the glass, like the stock player's.
        float artSize = u * 1.08f;
        v = dp * Math.max(.7f, Math.min(1.15f, u / (330 * dp)));
        art.set(0, top, width, top + artSize);

        // The card: translucent glass with a thin edge.
        paint.setShader(null);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0x80303034);
        canvas.drawRoundRect(card, radius, radius, paint);

        canvas.save();
        path.reset();
        path.addRoundRect(card, radius, radius, Path.Direction.CW);
        canvas.clipPath(path);
        if (artShader != null) {
            float scale = Math.max(art.width() / artwork.getWidth(), art.height() / artwork.getHeight());
            matrix.setScale(scale, scale);
            matrix.postTranslate(art.centerX() - artwork.getWidth() * scale / 2,
                    art.centerY() - artwork.getHeight() * scale / 2);
            artShader.setLocalMatrix(matrix);
            // Fade the picture itself out (an alpha mask, no opaque colour on top), so it melts into the
            // translucent card instead of ending in a dark band.
            int layer = canvas.saveLayer(art, null);
            paint.setShader(artShader);
            canvas.drawRect(art, paint);
            float fadeTop = art.top + art.height() * .5f;
            // A light shade under the title keeps it readable on bright pictures.
            paint.setShader(new LinearGradient(0, fadeTop, 0, art.bottom, 0x00000000, 0x55000000, Shader.TileMode.CLAMP));
            canvas.drawRect(art.left, fadeTop, art.right, art.bottom, paint);
            paint.setShader(new LinearGradient(0, fadeTop, 0, art.bottom, 0xff000000, 0x00000000, Shader.TileMode.CLAMP));
            paint.setXfermode(new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN));
            canvas.drawRect(art.left, fadeTop, art.right, art.bottom + 1, paint);
            paint.setXfermode(null);
            paint.setShader(null);
            canvas.restoreToCount(layer);
        } else {
            // A square in the middle of the picture area, like the stock tile's cover (the area itself is
            // as wide as the card but shorter, so insetting it evenly gave a tall rectangle).
            float side = Math.min(art.width(), artSize) * 0.4f;
            android.graphics.drawable.Drawable cover = stockCover();
            float coverW = side, coverH = side;
            if (cover != null && cover.getIntrinsicWidth() > 0 && cover.getIntrinsicHeight() > 0) {
                // Keep the stock drawable's own proportions inside that square.
                float aspect = (float) cover.getIntrinsicWidth() / cover.getIntrinsicHeight();
                if (aspect > 1) coverH = side / aspect;
                else coverW = side * aspect;
            }
            rect.set(art.centerX() - coverW / 2, art.centerY() - coverH / 2, art.centerX() + coverW / 2, art.centerY() + coverH / 2);
            if (cover != null) {
                // The stock media tile's own "nothing playing" cover (its rounded square and double note).
                cover.setBounds(Math.round(rect.left), Math.round(rect.top), Math.round(rect.right), Math.round(rect.bottom));
                cover.draw(canvas);
            } else {
                paint.setColor(0x1affffff);
                canvas.drawRoundRect(rect, 24 * dp, 24 * dp, paint);
                drawNote(canvas, rect.centerX(), rect.centerY(), rect.width() * 0.32f);
            }
        }
        drawAppBadge(canvas);
        canvas.restore();
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(1, dp * 0.6f));
        paint.setColor(0x26ffffff);
        canvas.drawRoundRect(card, radius, radius, paint);
        paint.setStyle(Paint.Style.FILL);

        contentLeft = 26 * dp;
        contentRight = width - 26 * dp;
        float textWidth = contentRight - contentLeft;
        CharSequence name = songTitle != null ? songTitle : noMediaText();
        drawMarquee(canvas, name.toString(), top + .86f * u, textWidth, width);
        if (!TextUtils.isEmpty(songArtist)) {
            canvas.drawText(TextUtils.ellipsize(songArtist, subtitle, textWidth, TextUtils.TruncateAt.END).toString(),
                    width / 2f, top + .95f * u, subtitle);
        }

        // Progress.
        progressY = top + 1.06f * u;
        long duration = duration();
        float fraction = scrubFraction >= 0 ? scrubFraction : duration > 0 ? position() / (float) duration : 0;
        drawBar(canvas, progressY, fraction, touchTarget == TARGET_PROGRESS ? 8 * dp : 4 * dp, 0xffe9e6ff);
        small.setTextAlign(Paint.Align.LEFT);
        canvas.drawText(time((long) (fraction * duration)), contentLeft, progressY + .085f * u, small);
        small.setTextAlign(Paint.Align.RIGHT);
        canvas.drawText(time(duration), contentRight, progressY + .085f * u, small);

        // Transport.
        controlsY = top + 1.31f * u;
        float step = (contentRight - contentLeft) / 4;
        int white = controller != null ? Color.WHITE : 0x66ffffff;
        drawAction(canvas, leftAction, contentLeft + 8 * dp, controlsY, white);
        drawSkip(canvas, contentLeft + step, controlsY, false, white);
        paint.setColor(touchTarget == TARGET_PLAY ? 0x40ffffff : 0x26ffffff);
        canvas.drawCircle(width / 2f, controlsY, 25 * dp, paint);
        if (playing()) drawPause(canvas, width / 2f, controlsY, white);
        else drawPlay(canvas, width / 2f, controlsY, white);
        drawSkip(canvas, contentRight - step, controlsY, true, white);
        drawAction(canvas, rightAction, contentRight - 8 * dp, controlsY, white);

        // Volume.
        volumeY = top + 1.52f * u;
        drawSpeaker(canvas, contentLeft + 8 * dp, volumeY, 1);
        drawSpeaker(canvas, contentRight - 14 * dp, volumeY, 2);
        float saveLeft = contentLeft, saveRight = contentRight;
        contentLeft += 40 * dp;
        contentRight -= 48 * dp;
        drawBar(canvas, volumeY, volume(), touchTarget == TARGET_VOLUME ? 10 * dp : 5 * dp, 0xccffffff);
        float volumeLeft = contentLeft, volumeRight = contentRight;
        contentLeft = saveLeft;
        contentRight = saveRight;
        volumeBarLeft = volumeLeft;
        volumeBarRight = volumeRight;

        // Media output: a compact pill like the stock one, icon and text side by side.
        outputY = top + 1.69f * u;
        String output = outputText().toString();
        float scaled = getResources().getDisplayMetrics().scaledDensity;
        int color = subtitle.getColor();
        float size = subtitle.getTextSize();
        subtitle.setTextSize(13 * scaled);
        subtitle.setColor(Color.WHITE);
        subtitle.setTextAlign(Paint.Align.LEFT);
        float iconSize = 21 * dp, gap = 6 * dp, padStart = 9 * dp, padEnd = 15 * dp, half = 18 * dp;
        float pillW = padStart + iconSize + gap + subtitle.measureText(output) + padEnd;
        rect.set(width / 2f - pillW / 2, outputY - half, width / 2f + pillW / 2, outputY + half);
        paint.setColor(touchTarget == TARGET_OUTPUT ? 0x40ffffff : 0x1fffffff);
        canvas.drawRoundRect(rect, half, half, paint);
        float textLeft = rect.left + padStart + iconSize + gap;
        drawOutputIcon(canvas, rect.left + padStart + iconSize / 2, outputY, iconSize / 2);
        canvas.drawText(output, textLeft, outputY - (subtitle.descent() + subtitle.ascent()) / 2, subtitle);
        subtitle.setTextSize(size);
        subtitle.setColor(color);
        subtitle.setTextAlign(Paint.Align.CENTER);
    }

    private float volumeBarLeft, volumeBarRight;
    /** The card's width unit (the card width, unless the card is squeezed in height). */
    private float u = 1;
    private String marqueeText;
    private long marqueeStart;


    /** The title, sliding sideways when it is too long to fit, like the stock player's. */
    private void drawMarquee(Canvas canvas, String text, float baseline, float space, int width) {
        float textWidth = title.measureText(text);
        if (textWidth <= space) {
            marqueeText = null;
            canvas.drawText(text, width / 2f, baseline, title);
            return;
        }
        long now = android.os.SystemClock.uptimeMillis();
        if (!text.equals(marqueeText)) {
            marqueeText = text;
            marqueeStart = now;
        }
        float gap = Math.max(48 * dp, space / 3), cycle = textWidth + gap;
        float travel = Math.max(0, now - marqueeStart - 1500) * 0.03f * dp;
        float offset = travel;
        // One full lap: the start of the title is back at the left edge, so rest there a moment again.
        if (travel >= cycle) {
            marqueeStart = now;
            offset = 0;
        }
        float left = contentLeft;
        float textTop = baseline - title.getTextSize() * 1.3f, textBottom = baseline + title.getTextSize() * .5f;
        int layer = canvas.saveLayer(left, textTop, left + space, textBottom, null);
        canvas.clipRect(left, textTop, left + space, textBottom);
        title.setTextAlign(Paint.Align.LEFT);
        canvas.drawText(text, left - offset, baseline, title);
        canvas.drawText(text, left - offset + cycle, baseline, title);
        title.setTextAlign(Paint.Align.CENTER);
        // Soft edges, like a stock marquee: letters fade in and out at both ends instead of being cut.
        float edge = 18 * dp;
        paint.setXfermode(new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_OUT));
        paint.setShader(new LinearGradient(left, 0, left + edge, 0, 0xff000000, 0x00000000, Shader.TileMode.CLAMP));
        if (offset > 0) canvas.drawRect(left, textTop, left + edge, textBottom, paint);
        paint.setShader(new LinearGradient(left + space - edge, 0, left + space, 0, 0x00000000, 0xff000000,
                Shader.TileMode.CLAMP));
        canvas.drawRect(left + space - edge, textTop, left + space, textBottom, paint);
        paint.setShader(null);
        paint.setXfermode(null);
        canvas.restoreToCount(layer);
        if (isShown()) postInvalidateOnAnimation();
    }
    /** Spacing unit for the controls under the artwork. */
    private float v = 1;

    private void drawBar(Canvas canvas, float y, float fraction, float thickness, int color) {
        fraction = Math.max(0, Math.min(1, fraction));
        rect.set(contentLeft, y - thickness / 2, contentRight, y + thickness / 2);
        paint.setColor(0x33ffffff);
        canvas.drawRoundRect(rect, thickness / 2, thickness / 2, paint);
        rect.right = contentLeft + (contentRight - contentLeft) * fraction;
        paint.setColor(color);
        if (rect.width() > 0) canvas.drawRoundRect(rect, thickness / 2, thickness / 2, paint);
    }

    private void drawAction(Canvas canvas, Drawable icon, float x, float y, int color) {
        if (icon == null) return;
        int half = Math.round(12 * dp);
        icon.setBounds(Math.round(x) - half, Math.round(y) - half, Math.round(x) + half, Math.round(y) + half);
        icon.setAlpha(Color.alpha(color));
        icon.draw(canvas);
    }

    private void drawPlay(Canvas canvas, float x, float y, int color) {
        float s = 10.5f * dp;
        path.reset();
        path.moveTo(x - s * 0.6f, y - s);
        path.lineTo(x + s, y);
        path.lineTo(x - s * 0.6f, y + s);
        path.close();
        paint.setColor(color);
        canvas.drawPath(path, paint);
    }

    private void drawPause(Canvas canvas, float x, float y, int color) {
        float h = 10.5f * dp, w = 4 * dp, gap = 3.2f * dp;
        paint.setColor(color);
        rect.set(x - gap - w, y - h, x - gap, y + h);
        canvas.drawRoundRect(rect, 2 * dp, 2 * dp, paint);
        rect.set(x + gap, y - h, x + gap + w, y + h);
        canvas.drawRoundRect(rect, 2 * dp, 2 * dp, paint);
    }

    private void drawSkip(Canvas canvas, float x, float y, boolean next, int color) {
        float s = 9 * dp, d = next ? 1 : -1;
        paint.setColor(color);
        path.reset();
        path.moveTo(x - d * s * 0.7f, y - s);
        path.lineTo(x + d * s * 0.7f, y);
        path.lineTo(x - d * s * 0.7f, y + s);
        path.close();
        canvas.drawPath(path, paint);
        float barX = x + d * s * 0.85f;
        rect.set(Math.min(barX, barX + d * 3 * dp), y - s, Math.max(barX, barX + d * 3 * dp), y + s);
        canvas.drawRoundRect(rect, 1.5f * dp, 1.5f * dp, paint);
    }

    /** The stock volume glyph: a rounded speaker in soft grey with short sound waves. */
    private void drawSpeaker(Canvas canvas, float x, float y, int waves) {
        float s = 6 * dp;
        paint.setColor(0x80ffffff);
        android.graphics.PathEffect previous = paint.getPathEffect();
        paint.setPathEffect(new android.graphics.CornerPathEffect(1.6f * dp));
        path.reset();
        path.moveTo(x - s * 0.9f, y - s * 0.5f);
        path.lineTo(x - s * 0.2f, y - s * 0.5f);
        path.lineTo(x + s * 0.5f, y - s * 1.15f);
        path.lineTo(x + s * 0.5f, y + s * 1.15f);
        path.lineTo(x - s * 0.2f, y + s * 0.5f);
        path.lineTo(x - s * 0.9f, y + s * 0.5f);
        path.close();
        canvas.drawPath(path, paint);
        paint.setPathEffect(previous);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.4f * dp);
        paint.setStrokeCap(Paint.Cap.ROUND);
        for (int i = 1; i <= waves; i++) {
            float r = s * (0.35f + 0.42f * i);
            rect.set(x + s * 0.5f - r, y - r, x + s * 0.5f + r, y + r);
            canvas.drawArc(rect, -38, 76, false, paint);
        }
        paint.setStyle(Paint.Style.FILL);
    }

    /** The stock media output mark: broadcast rings over a small triangle, inside a thin circle. */
    private void drawOutputIcon(Canvas canvas, float x, float y, float r) {
        paint.setColor(Color.WHITE);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeWidth(r * .12f);
        canvas.drawCircle(x, y, r * .94f, paint);
        paint.setStrokeWidth(r * .13f);
        float cy = y - r * .08f;
        for (float ring : new float[]{r * .3f, r * .56f}) {
            rect.set(x - ring, cy - ring, x + ring, cy + ring);
            canvas.drawArc(rect, 140, 260, false, paint);
        }
        paint.setStyle(Paint.Style.FILL);
        path.reset();
        path.moveTo(x, cy + r * .05f);
        path.lineTo(x + r * .42f, y + r * .7f);
        path.lineTo(x - r * .42f, y + r * .7f);
        path.close();
        canvas.drawPath(path, paint);
    }

    private android.graphics.drawable.Drawable stockCover;
    private boolean stockCoverLooked;

    /** SystemUI's default media cover (ic_oplus_media_panel_cover_default), as on the stock media tile, or null. */
    private android.graphics.drawable.Drawable stockCover() {
        if (stockCoverLooked) return stockCover;
        stockCoverLooked = true;
        try {
            int id = getResources().getIdentifier("ic_oplus_media_panel_cover_default", "drawable", "com.android.systemui");
            if (id != 0) stockCover = getContext().getDrawable(id);
        } catch (RuntimeException unavailable) {
            stockCover = null;
        }
        com.mi.onextbox.lsp.compat.ModernHookRuntime.INSTANCE.log(android.util.Log.INFO, ControlCentreModule.TAG,
                "Rail media: stock default cover " + (stockCover != null ? "found" : "missing, drawing own note"), null);
        return stockCover;
    }

    private void drawNote(Canvas canvas, float x, float y, float s) {
        paint.setColor(0x80ffffff);
        canvas.drawCircle(x - s * 0.45f, y + s * 0.6f, s * 0.32f, paint);
        rect.set(x - s * 0.2f, y - s * 0.9f, x - s * 0.08f, y + s * 0.6f);
        canvas.drawRect(rect, paint);
        rect.set(x - s * 0.2f, y - s * 0.9f, x + s * 0.55f, y - s * 0.62f);
        canvas.drawRect(rect, paint);
    }

    private static String time(long millis) {
        long seconds = Math.max(0, millis / 1000);
        return String.format(java.util.Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60);
    }

    private boolean korean() {
        return "ko".equals(getResources().getConfiguration().getLocales().get(0).getLanguage());
    }

    private CharSequence noMediaText() { return korean() ? "재생 중인 미디어 없음" : "Not playing"; }

    private CharSequence outputText() { return korean() ? "미디어 출력" : "Media output"; }

    // ---- Touch ----

    @Override public boolean onTouchEvent(MotionEvent event) {
        float x = event.getX(), y = event.getY();
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                touchTarget = target(x, y);
                if (touchTarget < 0) return false;
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                if (touchTarget == TARGET_PROGRESS) scrubFraction = fraction(x, contentLeft, contentRight);
                if (touchTarget == TARGET_VOLUME) volumeFraction = fraction(x, volumeBarLeft, volumeBarRight);
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_MOVE -> {
                if (touchTarget == TARGET_PROGRESS) scrubFraction = fraction(x, contentLeft, contentRight);
                else if (touchTarget == TARGET_VOLUME) {
                    volumeFraction = fraction(x, volumeBarLeft, volumeBarRight);
                    setVolume(volumeFraction);
                }
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_UP -> {
                perform(touchTarget, x);
                endTouch();
                return true;
            }
            case MotionEvent.ACTION_CANCEL -> {
                endTouch();
                return true;
            }
            default -> {
                return true;
            }
        }
    }

    private void endTouch() {
        touchTarget = -1;
        scrubFraction = -1;
        volumeFraction = -1;
        invalidate();
    }

    private int target(float x, float y) {
        float slop = 22 * dp;
        if (art.contains(x, y) && y < art.bottom - 40 * dp) return TARGET_ART;
        if (Math.abs(y - progressY) < slop && x > contentLeft - slop && x < contentRight + slop) return TARGET_PROGRESS;
        if (Math.abs(y - volumeY) < slop && x > volumeBarLeft - slop && x < volumeBarRight + slop) return TARGET_VOLUME;
        if (Math.abs(y - outputY) < slop) return Math.abs(x - getWidth() / 2f) < 80 * dp ? TARGET_OUTPUT : -1;
        if (Math.abs(y - controlsY) < 34 * dp) {
            float step = (contentRight - contentLeft) / 4;
            float[] centers = {contentLeft + 8 * dp, contentLeft + step, getWidth() / 2f, contentRight - step,
                    contentRight - 8 * dp};
            int best = -1;
            float bestDistance = step / 2;
            for (int i = 0; i < centers.length; i++) {
                float distance = Math.abs(x - centers[i]);
                if (distance < bestDistance) {
                    best = i;
                    bestDistance = distance;
                }
            }
            if (best >= 0) return TARGET_LEFT + best;
        }
        return -1;
    }

    private static float fraction(float x, float left, float right) {
        return right > left ? Math.max(0, Math.min(1, (x - left) / (right - left))) : 0;
    }

    private void perform(int target, float x) {
        if (target < 0) return;
        if (target == TARGET_OUTPUT) {
            StockHaptics.perform(this, HapticFeedbackConstants.CONTEXT_CLICK);
            openOutput();
            return;
        }
        if (controller == null) return;
        MediaController.TransportControls transport = controller.getTransportControls();
        try {
            switch (target) {
                case TARGET_ART -> openApp();
                case TARGET_PROGRESS -> {
                    long duration = duration();
                    if (duration > 0 && scrubFraction >= 0) transport.seekTo((long) (scrubFraction * duration));
                }
                case TARGET_LEFT -> { if (leftCustom != null) transport.sendCustomAction(leftCustom, null); }
                case TARGET_RIGHT -> { if (rightCustom != null) transport.sendCustomAction(rightCustom, null); }
                case TARGET_PREVIOUS -> transport.skipToPrevious();
                case TARGET_NEXT -> transport.skipToNext();
                case TARGET_PLAY -> {
                    if (playing()) transport.pause();
                    else transport.play();
                }
                default -> { }
            }
            if (target != TARGET_PROGRESS && target != TARGET_VOLUME) {
                StockHaptics.perform(this, HapticFeedbackConstants.CONTEXT_CLICK);
            }
        } catch (RuntimeException error) {
            Log.w(ControlCentreModule.TAG, "Rail media: action failed", error);
        }
    }

    /**
     * The album art opens the playing app: its session activity (allowed to start from the background, which
     * the plain send() was not), else its launcher activity, then the panels close so the app shows.
     */
    private void openApp() {
        String app = controller.getPackageName();
        boolean opened = false;
        PendingIntent open = controller.getSessionActivity();
        if (open != null) {
            try {
                android.app.ActivityOptions options = android.app.ActivityOptions.makeBasic();
                if (android.os.Build.VERSION.SDK_INT >= 34) {
                    options.setPendingIntentBackgroundActivityStartMode(
                            android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED);
                }
                open.send(getContext(), 0, null, null, null, null, options.toBundle());
                opened = true;
            } catch (PendingIntent.CanceledException | RuntimeException failed) {
                com.mi.onextbox.lsp.compat.ModernHookRuntime.INSTANCE.log(Log.WARN, ControlCentreModule.TAG, "Rail media (drawn): session activity of " + app + " failed", failed);
            }
        }
        if (!opened) {
            Intent launch = app == null ? null : getContext().getPackageManager().getLaunchIntentForPackage(app);
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
                getContext().startActivity(launch);
                opened = true;
            }
        }
        com.mi.onextbox.lsp.compat.ModernHookRuntime.INSTANCE.log(Log.INFO, ControlCentreModule.TAG, "Rail media (drawn): album art "
                + (opened ? "opened " + app : "found nothing to open for " + app), null);
        if (!opened) return;
        try {
            @android.annotation.SuppressLint("WrongConstant")
            Object bar = getContext().getSystemService("statusbar");
            bar.getClass().getMethod("collapsePanels").invoke(bar);
        } catch (ReflectiveOperationException | RuntimeException error) {
            com.mi.onextbox.lsp.compat.ModernHookRuntime.INSTANCE.log(Log.WARN, ControlCentreModule.TAG, "Rail media (drawn): unable to close the panels", error);
        }
    }

    /** Opens the stock media output picker for the playing app. */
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
}
