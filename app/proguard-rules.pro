# Minimal ProGuard / R8 rules for ClearPDF.
# Keep custom views referenced from XML layouts intact.
-keep class com.clearpdf.app.ui.viewer.ZoomablePdfRecyclerView {
    public <init>(android.content.Context);
    public <init>(android.content.Context, android.util.AttributeSet);
    public <init>(android.content.Context, android.util.AttributeSet, int);
}
