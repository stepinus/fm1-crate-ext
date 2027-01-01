-keep class com.toonvank.crate.Emulator { native <methods>; }
-dontwarn org.slf4j.**
# ONNX Runtime's JNI binding is looked up by reflection; minifyEnabled would strip it.
-keep class ai.onnxruntime.** { *; }
# WorkManager's database is made by reflection.
-keep class * extends androidx.room.RoomDatabase { <init>(); }
-keep class * extends androidx.work.ListenableWorker { <init>(android.content.Context, androidx.work.WorkerParameters); }
