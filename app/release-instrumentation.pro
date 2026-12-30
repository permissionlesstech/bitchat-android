# Keep only the real analyzer entry point for tests so release R8 exercises the
# same code path used by ScannerView.
-keep class com.bitchat.android.ui.QRCodeAnalyzer {
    <init>(kotlin.jvm.functions.Function1);
    public void analyze(androidx.camera.core.ImageProxy);
}
# CameraX's public frame interfaces are implemented by the synthetic test source.
-keep interface androidx.camera.core.ImageProxy { *; }
-keep interface androidx.camera.core.ImageInfo { *; }
