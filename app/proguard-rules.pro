# Keep model classes readable if serialized
-keepattributes *Annotation*
-keep class com.muaskar.focus.model.** { *; }

# Keep Android entry points, lock engine, accessibility & direct-boot receivers
-keep class com.muaskar.focus.MainActivity { *; }
-keep class com.muaskar.focus.service.** { *; }
-keep class com.muaskar.focus.receiver.** { *; }
-keep class com.muaskar.focus.audio.** { *; }

# Keep custom XML views inflated by reflection
-keep class com.muaskar.focus.ui.** {
    public <init>(android.content.Context);
    public <init>(android.content.Context, android.util.AttributeSet);
    public <init>(android.content.Context, android.util.AttributeSet, int);
}
