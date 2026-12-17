package app.tabside;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.ImageFormat;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Size;
import android.view.Gravity;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.ReaderException;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;

/** Looks through the camera for the QR code in the Tabside window. Pictures are examined in memory and never kept. */
@SuppressLint("ViewConstructor")
final class Scan extends FrameLayout implements SurfaceHolder.Callback {
    interface Done {
        /** What a code says. Returns whether it was the right kind, which ends the search. */
        boolean code(String text);
        void failed();
        void closed();
    }

    private final Done done;
    private final SurfaceView view;
    private final TextView says;
    private final HandlerThread thread = new HandlerThread("camera");
    private final Handler q;
    private final CameraManager cameras;
    private String id;
    private float shape = 16f / 9;
    private Size size = new Size(1280, 720);
    private volatile boolean over;

    // Used on q only.
    private CameraDevice camera;
    private CameraCaptureSession session;
    private ImageReader reader;

    Scan(Context c, Ui ui, Done done) {
        super(c);
        this.done = done;
        setBackgroundColor(0xFF000000);
        setClickable(true);
        thread.start();
        q = new Handler(thread.getLooper());
        cameras = (CameraManager) c.getSystemService(Context.CAMERA_SERVICE);
        view = new SurfaceView(c);
        view.setZOrderMediaOverlay(true);           // in front of the Mac's picture, behind the buttons
        says = ui.text("Point the camera at the QR code in the Tabside window on your Mac", 17, Ui.TEXT);
        says.setGravity(Gravity.CENTER);
        says.setBackground(ui.box(0xD01D222B, 12, 0));
        says.setPadding(ui.px(18), ui.px(12), ui.px(18), ui.px(12));
        addView(view, new LayoutParams(Ui.FILL, Ui.FILL, Gravity.CENTER));
        LayoutParams p = new LayoutParams(Ui.WRAP, Ui.WRAP, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        p.bottomMargin = ui.px(28);
        addView(says, p);
        p = new LayoutParams(Ui.WRAP, Ui.WRAP, Gravity.TOP | Gravity.RIGHT);
        p.setMargins(0, ui.px(20), ui.px(20), 0);
        TextView x = ui.button("Cancel", 16, done::closed);
        x.setPadding(ui.px(22), 0, ui.px(22), 0);
        addView(x, p);
        if (choose(c)) { view.getHolder().setFixedSize(size.getWidth(), size.getHeight()); view.getHolder().addCallback(this); }
        else post(done::failed);
    }

    /** The camera on the back if there is one, at about 1280 pixels: enough for a code, quick to search. */
    @SuppressWarnings("deprecation")
    private boolean choose(Context c) {
        try {
            for (String n : cameras.getCameraIdList()) {
                Integer way = cameras.getCameraCharacteristics(n).get(CameraCharacteristics.LENS_FACING);
                if (id == null || (way != null && way == CameraCharacteristics.LENS_FACING_BACK)) id = n;
                if (way != null && way == CameraCharacteristics.LENS_FACING_BACK) break;
            }
            if (id == null) return false;
            CameraCharacteristics about = cameras.getCameraCharacteristics(id);
            StreamConfigurationMap map = about.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            Size[] all = map == null ? null : map.getOutputSizes(ImageFormat.YUV_420_888);
            if (all == null || all.length == 0) return false;
            size = all[0];
            for (Size s : all) if (Math.abs(s.getWidth() - 1280) + Math.abs(s.getHeight() - 720) < Math.abs(size.getWidth() - 1280) + Math.abs(size.getHeight() - 720)) size = s;
            Integer turned = about.get(CameraCharacteristics.SENSOR_ORIENTATION);
            WindowManager w = (WindowManager) c.getSystemService(Context.WINDOW_SERVICE);
            int turn = (turned == null ? 0 : turned) - w.getDefaultDisplay().getRotation() * 90;
            shape = (float) size.getWidth() / size.getHeight();
            if (turn % 180 != 0) shape = 1 / shape;
            return true;
        } catch (CameraAccessException | RuntimeException e) { android.util.Log.w("Tabside", "camera", e); return false; }
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        LayoutParams p = (LayoutParams) view.getLayoutParams();
        p.width = Math.min(w, Math.round(h * shape));
        p.height = Math.round(p.width / shape);
        post(() -> view.setLayoutParams(p));
    }

    @Override public void surfaceCreated(SurfaceHolder h) { q.post(this::open); }
    @Override public void surfaceChanged(SurfaceHolder h, int f, int w, int hh) { }
    @Override public void surfaceDestroyed(SurfaceHolder h) { q.post(this::shut); }

    private void fail(String why, Throwable e) {
        android.util.Log.w("Tabside", "camera: " + why, e);
        if (!over) post(done::failed);
    }

    @SuppressLint("MissingPermission")
    private void open() {
        if (over || camera != null) return;
        reader = ImageReader.newInstance(size.getWidth(), size.getHeight(), ImageFormat.YUV_420_888, 2);
        reader.setOnImageAvailableListener(this::look, q);
        try {
            cameras.openCamera(id, new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice c) { camera = c; if (over) shut(); else begin(); }
                @Override public void onDisconnected(CameraDevice c) { c.close(); camera = null; fail("taken by another app", null); }
                @Override public void onError(CameraDevice c, int error) { c.close(); camera = null; fail("error " + error, null); }
            }, q);
        } catch (CameraAccessException | RuntimeException e) { fail("open", e); }
    }

    @SuppressWarnings("deprecation")
    private void begin() {
        try {
            CaptureRequest.Builder r = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            r.addTarget(view.getHolder().getSurface());
            r.addTarget(reader.getSurface());
            r.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
            camera.createCaptureSession(Arrays.asList(view.getHolder().getSurface(), reader.getSurface()), new CameraCaptureSession.StateCallback() {
                @Override public void onConfigured(CameraCaptureSession s) {
                    session = s;
                    try { if (camera != null && !over) s.setRepeatingRequest(r.build(), null, q); } catch (CameraAccessException | RuntimeException e) { fail("start", e); }
                }
                @Override public void onConfigureFailed(CameraCaptureSession s) { fail("set up", null); }
            }, q);
        } catch (CameraAccessException | RuntimeException e) { fail("prepare", e); }
    }

    private final QRCodeReader codes = new QRCodeReader();
    private final Map<DecodeHintType, Object> hard = Collections.singletonMap(DecodeHintType.TRY_HARDER, true);
    private byte[] grey = new byte[0];
    private String last;

    private void look(ImageReader from) {
        int w, h;
        try (Image i = from.acquireLatestImage()) {
            if (i == null || over) return;
            w = i.getWidth();
            h = i.getHeight();
            ByteBuffer b = i.getPlanes()[0].getBuffer();        // brightness only
            int row = i.getPlanes()[0].getRowStride();
            if (grey.length != w * h) grey = new byte[w * h];
            for (int y = 0; y < h; y++) { b.position(y * row); b.get(grey, y * w, w); }
        } catch (RuntimeException e) { return; }
        String text = read(grey, w, h);
        if (text == null || text.equals(last)) return;
        last = text;
        post(() -> { if (!over && !done.code(text)) says.setText("That is a different QR code. Use the one in the Tabside window on your Mac."); });
    }

    /** The QR code in a greyscale picture, or null. */
    private String read(byte[] pixels, int w, int h) {
        try { return codes.decode(new BinaryBitmap(new HybridBinarizer(new PlanarYUVLuminanceSource(pixels, w, h, 0, 0, w, h, false))), hard).getText(); }
        catch (ReaderException | RuntimeException e) { return null; }
        finally { codes.reset(); }
    }

    private void shut() {
        try { if (session != null) session.close(); if (camera != null) camera.close(); } catch (RuntimeException ignored) { }
        session = null;
        camera = null;
        if (reader != null) reader.close();
        reader = null;
    }

    void close() {
        if (over) return;
        over = true;
        q.post(this::shut);
        q.postDelayed(thread::quitSafely, 3000);        // a camera still opening has to be told to close again
    }
}
