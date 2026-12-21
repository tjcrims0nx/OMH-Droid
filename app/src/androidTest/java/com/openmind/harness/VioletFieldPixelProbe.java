package com.openmind.harness;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

/** Android rasterization probe; all pixels are sampled within one frame on the activity main thread. */
final class VioletFieldPixelProbe {
    private VioletFieldPixelProbe() {}

    static boolean matches(View target, boolean expectChange) {
        if (target == null || !target.isShown() || target.getWindowVisibility() != View.VISIBLE
                || !(target.getBackground() instanceof VioletField)) return false;
        Drawable field = target.getBackground();
        Rect bounds = field.getBounds();
        if (bounds.width() <= 100 || bounds.height() <= 100) return false;
        int x = Math.round(bounds.width() * .34f);
        int y = Math.round(bounds.height() * .42f);
        int farX = bounds.width() - 2;
        int farY = 1;
        int original = pixel(field, bounds.left + x, bounds.top + y);
        int far = pixel(field, bounds.left + farX, bounds.top + farY);
        assertNotEquals("the untapped field is not a flat color", original, far);
        long time = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(time, time, MotionEvent.ACTION_DOWN, x, y, 0);
        MotionEvent cancel = MotionEvent.obtain(time, time, MotionEvent.ACTION_CANCEL, x, y, 0);
        try {
            target.dispatchTouchEvent(down);
            int touched = pixel(field, bounds.left + x, bounds.top + y);
            assertEquals("the far corner does not pick up the touch tint",
                    far, pixel(field, bounds.left + farX, bounds.top + farY));
            return expectChange == (original != touched);
        } finally {
            target.dispatchTouchEvent(cancel);
            down.recycle();
            cancel.recycle();
        }
    }

    private static int pixel(Drawable field, int x, int y) {
        Bitmap bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
        try {
            Canvas canvas = new Canvas(bitmap);
            canvas.translate(-x, -y);
            field.draw(canvas);
            return bitmap.getPixel(0, 0);
        } finally {
            bitmap.recycle();
        }
    }
}
