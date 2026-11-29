# Keep Android entry points & custom views referenced from XML/Manifest
-keep public class com.ime.keyboard.IMEApplication
-keep public class com.ime.keyboard.ime.SmartInputMethodService
-keep public class com.ime.keyboard.ui.** extends androidx.appcompat.app.AppCompatActivity
-keep public class com.ime.keyboard.ime.AntiMistouchKeyboardView {
    public <init>(android.content.Context);
    public <init>(android.content.Context, android.util.AttributeSet);
}
-keep public class com.ime.keyboard.ime.CandidateBarView {
    public <init>(android.content.Context);
    public <init>(android.content.Context, android.util.AttributeSet);
}

# Preserve line numbers for crash diagnostics without keeping unused code
-keepattributes SourceFile,LineNumberTable
