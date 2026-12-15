package com.diy.dexlivewall;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.media.MediaPlayer;
import android.os.Build;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;

import java.io.File;
import java.io.FileInputStream;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class MainHook implements IXposedHookLoadPackage {

    private static final String TAG = "[DexLiveWall] ";
    private static final String VIEW_TAG = "DEX_LIVE_WALLPAPER_VIEW";

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        String pkg = lpparam.packageName;
        if (!"com.sec.android.app.desktoplauncher".equals(pkg)
                && !"com.sec.android.app.launcher".equals(pkg)) {
            return;
        }

        XposedBridge.log(TAG + "Loaded into: " + pkg);

        XC_MethodHook ensureAndResume = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Activity activity = (Activity) param.thisObject;
                if (!isDexHomeActivity(activity, pkg)) return;
                View decor = activity.getWindow() != null ? activity.getWindow().getDecorView() : null;
                Runnable task = () -> {
                    hideStaticDexWallpaper(activity);
                    VideoWallpaperView v = findVideoView(activity);
                    if (v == null) {
                        attachVideoLayer(activity);
                    } else {
                        v.resumeVideo();
                    }
                };
                if (decor != null) {
                    decor.post(task);
                    decor.postDelayed(() -> hideStaticDexWallpaper(activity), 600);
                } else {
                    task.run();
                }
            }
        };

        XposedHelpers.findAndHookMethod(Activity.class, "onStart", ensureAndResume);
        XposedHelpers.findAndHookMethod(Activity.class, "onResume", ensureAndResume);

        XposedHelpers.findAndHookMethod(Activity.class, "onStop", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                VideoWallpaperView v = findVideoView((Activity) param.thisObject);
                if (v != null) v.pauseVideo();
            }
        });

        XposedHelpers.findAndHookMethod(Activity.class, "onDestroy", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                VideoWallpaperView v = findVideoView((Activity) param.thisObject);
                if (v != null) v.releasePlayer();
            }
        });
    }

    private boolean isDexHomeActivity(Activity activity, String pkg) {
        String cls = activity.getClass().getName();
        if (cls.contains("Settings") || cls.contains("Picker") || cls.contains("Dialog")) {
            return false;
        }
        if (!(cls.contains("Launcher") || cls.contains("Desktop") || cls.contains("Home"))) {
            return false;
        }

        int displayId = 0;
        if (Build.VERSION.SDK_INT >= 30 && activity.getDisplay() != null) {
            displayId = activity.getDisplay().getDisplayId();
        } else if (activity.getWindowManager() != null
                && activity.getWindowManager().getDefaultDisplay() != null) {
            displayId = activity.getWindowManager().getDefaultDisplay().getDisplayId();
        }

        return !("com.sec.android.app.launcher".equals(pkg) && displayId == 0);
    }

    private void hideStaticDexWallpaper(Activity activity) {
        try {
            if (activity.getWindow() != null) {
                activity.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
            }
            ViewGroup content = activity.findViewById(android.R.id.content);
            if (content == null) return;
            int rootW = content.getWidth();
            int rootH = content.getHeight();
            scanAndHideWallpaper(content, rootW, rootH, 0);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Loi an anh nen tinh: " + t.getMessage());
        }
    }

    private void scanAndHideWallpaper(View view, int rootW, int rootH, int depth) {
        if (view == null || depth > 5 || VIEW_TAG.equals(view.getTag())) return;

        String clsName = view.getClass().getName().toLowerCase();
        String resName = "";
        try {
            if (view.getId() != View.NO_ID) {
                resName = view.getResources().getResourceEntryName(view.getId()).toLowerCase();
            }
        } catch (Throwable ignored) {}

        boolean isWallpaperName = clsName.contains("wallpaper") || resName.contains("wallpaper");
        boolean isFullScreenImage = (view instanceof ImageView)
                && rootW > 0 && rootH > 0
                && view.getWidth() >= rootW * 0.9
                && view.getHeight() >= rootH * 0.9;

        if (isWallpaperName || isFullScreenImage) {
            if (view.getAlpha() > 0f) {
                view.setAlpha(0f);
                XposedBridge.log(TAG + "Da an lop nen tinh: " + view.getClass().getSimpleName() + " (" + resName + ")");
            }
        }

        if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            if (depth <= 1) {
                vg.setBackgroundColor(Color.TRANSPARENT);
            }
            for (int i = 0; i < vg.getChildCount(); i++) {
                scanAndHideWallpaper(vg.getChildAt(i), rootW, rootH, depth + 1);
            }
        }
    }

    private void attachVideoLayer(Activity activity) {
        try {
            ViewGroup content = activity.findViewById(android.R.id.content);
            if (content == null || content.findViewWithTag(VIEW_TAG) != null) return;

            File videoFile = resolveVideoFile(activity);
            if (videoFile == null) {
                XposedBridge.log(TAG + "Khong tim thay file dex_wall.mp4");
                return;
            }

            VideoWallpaperView videoView = new VideoWallpaperView(activity, videoFile);
            videoView.setTag(VIEW_TAG);
            videoView.setClickable(false);
            videoView.setFocusable(false);
            videoView.setFocusableInTouchMode(false);

            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
            );

            content.addView(videoView, 0, lp);
            XposedBridge.log(TAG + "Da gan VideoWallpaperView: " + videoFile.getAbsolutePath());
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Loi attachVideoLayer: " + t.getMessage());
        }
    }

    private File resolveVideoFile(Context ctx) {
        File internal = new File(ctx.getFilesDir(), "dex_wall.mp4");
        if (internal.exists() && internal.canRead()) return internal;

        File external = new File("/sdcard/dex_wall.mp4");
        if (external.exists() && external.canRead()) return external;

        return null;
    }

    private VideoWallpaperView findVideoView(Activity activity) {
        if (activity == null) return null;
        ViewGroup content = activity.findViewById(android.R.id.content);
        if (content == null) return null;
        View v = content.findViewWithTag(VIEW_TAG);
        return (v instanceof VideoWallpaperView) ? (VideoWallpaperView) v : null;
    }

    private static class VideoWallpaperView extends TextureView implements TextureView.SurfaceTextureListener {
        private final File videoFile;
        private MediaPlayer mediaPlayer;
        private Surface surface;
        private boolean isPrepared = false;
        private boolean shouldPlay = true;
        private int videoW = 0;
        private int videoH = 0;

        VideoWallpaperView(Context context, File videoFile) {
            super(context);
            this.videoFile = videoFile;
            setSurfaceTextureListener(this);
        }

        @Override
        public void onSurfaceTextureAvailable(SurfaceTexture st, int width, int height) {
            XposedBridge.log(TAG + "Surface ready: " + width + "x" + height);
            surface = new Surface(st);
            initPlayer();
        }

        @Override
        public void onSurfaceTextureSizeChanged(SurfaceTexture st, int width, int height) {
            applyCenterCrop(width, height);
        }

        @Override
        public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
            releasePlayer();
            return true;
        }

        @Override
        public void onSurfaceTextureUpdated(SurfaceTexture st) {}

        private void initPlayer() {
            releasePlayer();
            try {
                mediaPlayer = new MediaPlayer();
                mediaPlayer.setSurface(surface);
                try (FileInputStream fis = new FileInputStream(videoFile)) {
                    mediaPlayer.setDataSource(fis.getFD(), 0, videoFile.length());
                }
                mediaPlayer.setLooping(true);
                mediaPlayer.setVolume(0f, 0f);

                mediaPlayer.setOnVideoSizeChangedListener((mp, w, h) -> {
                    videoW = w;
                    videoH = h;
                    applyCenterCrop(getWidth(), getHeight());
                });

                mediaPlayer.setOnPreparedListener(mp -> {
                    isPrepared = true;
                    applyCenterCrop(getWidth(), getHeight());
                    if (shouldPlay) mp.start();
                    XposedBridge.log(TAG + "Video dang phat: " + videoW + "x" + videoH);
                });

                mediaPlayer.setOnErrorListener((mp, what, extra) -> {
                    XposedBridge.log(TAG + "MediaPlayer error: " + what + "/" + extra);
                    return true;
                });

                mediaPlayer.prepareAsync();
            } catch (Throwable t) {
                XposedBridge.log(TAG + "Loi khoi tao MediaPlayer: " + t.getMessage());
            }
        }

        private void applyCenterCrop(int viewW, int viewH) {
            if (videoW <= 0 || videoH <= 0 || viewW <= 0 || viewH <= 0) return;

            float viewRatio = (float) viewW / viewH;
            float videoRatio = (float) videoW / videoH;
            float scaleX = 1f;
            float scaleY = 1f;

            if (videoRatio > viewRatio) {
                scaleX = videoRatio / viewRatio;
            } else {
                scaleY = viewRatio / videoRatio;
            }

            Matrix matrix = new Matrix();
            matrix.setScale(scaleX, scaleY, viewW / 2f, viewH / 2f);
            setTransform(matrix);
        }

        void pauseVideo() {
            shouldPlay = false;
            try {
                if (mediaPlayer != null && isPrepared && mediaPlayer.isPlaying()) {
                    mediaPlayer.pause();
                }
            } catch (Throwable ignored) {}
        }

        void resumeVideo() {
            shouldPlay = true;
            try {
                if (mediaPlayer != null && isPrepared && !mediaPlayer.isPlaying()) {
                    mediaPlayer.start();
                }
            } catch (Throwable ignored) {}
        }

        void releasePlayer() {
            isPrepared = false;
            try {
                if (mediaPlayer != null) {
                    mediaPlayer.stop();
                    mediaPlayer.reset();
                    mediaPlayer.release();
                    mediaPlayer = null;
                }
            } catch (Throwable ignored) {}
            if (surface != null) {
                surface.release();
                surface = null;
            }
        }
    }
}
