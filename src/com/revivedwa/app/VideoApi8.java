package com.revivedwa.app;

import android.graphics.Bitmap;
import android.media.ThumbnailUtils;
import android.provider.MediaStore;

/** Only loaded on Android 2.2+ (ThumbnailUtils.createVideoThumbnail is API 8). */
final class VideoApi8 {
    private VideoApi8() {}
    static Bitmap thumbnail(String path) { return ThumbnailUtils.createVideoThumbnail(path, MediaStore.Images.Thumbnails.MINI_KIND); }
}
