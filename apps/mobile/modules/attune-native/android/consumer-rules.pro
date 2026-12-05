# Stable local history schema (Gson 2.8.9 uses reflective field names and generic signatures).
-keepattributes Signature
-keep class com.google.gson.reflect.TypeToken { *; }
-keep class * extends com.google.gson.reflect.TypeToken
-keep class app.attune.attunenative.history.*HistoryRecord { <fields>; }
-keep class app.attune.attunenative.history.AttentionAppAggregate { <fields>; }
-keep class app.attune.attunenative.history.NativeHistoryStore$HistoryEnvelope { <fields>; }
-keep class app.attune.attunenative.history.NotificationRecordJsonAdapter { *; }
# Encrypted Focus state/model/timetable schema is serialized locally with Gson.
-keep class app.attune.attunenative.focus.** { <fields>; }

# Protobuf Lite reflects over generated fields (including MediaPipe SystemInfo.platform_).
# https://github.com/protocolbuffers/protobuf/blob/v26.1/java/lite.md
-keep class * extends com.google.protobuf.GeneratedMessageLite { *; }

# MediaPipe 0.10.26 AARs omit these upstream JNI/callback consumer rules.
# https://github.com/google-ai-edge/mediapipe/blob/v0.10.26/mediapipe/java/com/google/mediapipe/framework/proguard.pgcfg
-keep public interface com.google.mediapipe.framework.* { public *; }
-keep public class com.google.mediapipe.framework.Packet {
  public static *** create(***);
  public long getNativeHandle();
  public void release();
}
-keep public class com.google.mediapipe.framework.PacketCreator {
  *** releaseWithSyncToken(...);
}
-keep public class com.google.mediapipe.framework.MediaPipeException {
  <init>(int, byte[]);
}
-keep class com.google.mediapipe.framework.ProtoUtil$SerializedMessage { *; }

# MediaPipe's Flogger 0.6 backend discovers logger callers from the Java stack and
# loads its platform reflectively. R8 inlining breaks Graph's static initializer.
-keep class com.google.common.flogger.** { *; }
# Encrypted Priority Inbox and learned chat preferences use stable Gson field names.
-keep class app.attune.attunenative.notification.InboxEntry { <fields>; }
-keep class app.attune.attunenative.notification.InboxState { *; }
-keep class app.attune.attunenative.notification.InboxVerdict { *; }
-keep class app.attune.attunenative.notification.PersonalizationState { <fields>; }
-keep class app.attune.attunenative.notification.ChatProfile { <fields>; }
-keep class app.attune.attunenative.notification.FeedbackEvent { <fields>; }
-keep class app.attune.attunenative.notification.FeedbackKind { *; }
-keep class app.attune.attunenative.notification.ChatRule { *; }
-keep class app.attune.attunenative.notification.SenderTier { *; }
-keep class app.attune.attunenative.notification.ExplanationLine { <fields>; }
-keep class app.attune.attunenative.notification.ScoreComponents { <fields>; }

# ONNX Runtime's JNI layer finds its Java classes, constructors and fields by name
# (TensorInfo, OnnxTensor, OrtSession...). R8 renaming them crashes inference with a native
# abort in convertToTensorInfo as soon as the notification meaning model runs.
-keep class ai.onnxruntime.** { *; }
-keepclasseswithmembernames class ai.onnxruntime.** { native <methods>; }
