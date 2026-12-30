# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# Uncomment this to preserve the line number information for
# debugging stack traces.
#-keepattributes SourceFile,LineNumberTable

# If you keep the line number information, uncomment this to
# hide the original source file name.
#-renamesourcefileattribute SourceFile

# WorkManager workers instantiated reflectively in fullRelease builds
-keep class app.aaps.plugins.aps.openAPSAIMI.steps.AIMIHealthConnectWorkerMTR { *; }
-keep class app.aaps.plugins.aps.openAPSAIMI.physio.PhysioRealtimeWorker { *; }
-keep class app.aaps.plugins.aps.openAPSAIMI.physio.PhysioMetabolicWorker { *; }
-keep class app.aaps.plugins.aps.openAPSAIMI.physio.PhysioDailyWorker { *; }
-keep class app.aaps.plugins.aps.openAPSAIMI.physio.PhysioPipelineWatchdogWorker { *; }
-keep class app.aaps.plugins.aps.openAPSAIMI.autodrive.learning.AutodriveNeuralTrainerWorker { *; }

# Keep Context / Physio / Mode Analyzer data models & enums (used in JSON serialization & reflection)
-keep class app.aaps.plugins.aps.openAPSAIMI.context.ContextIntent { *; }
-keep class app.aaps.plugins.aps.openAPSAIMI.context.ContextIntent$* { *; }
-keep class app.aaps.plugins.aps.openAPSAIMI.context.ContextMode { *; }
-keep class app.aaps.plugins.aps.openAPSAIMI.physio.PhysioStateMTR { *; }
-keep class app.aaps.plugins.aps.openAPSAIMI.physio.PhysioMultipliersMTR { *; }
-keep class app.aaps.plugins.aps.openAPSAIMI.physio.PhysioContextMTR { *; }
-keep class app.aaps.plugins.aps.openAPSAIMI.physio.PhysioFeaturesMTR { *; }
-keep class app.aaps.plugins.aps.openAPSAIMI.physio.PhysioBaselineMTR { *; }
-keep class app.aaps.plugins.aps.openAPSAIMI.advisor.AimiModeHistoryAnalyzer$* { *; }

# Health Connect SDK reflective metadata
-keep class androidx.health.connect.client.records.** { *; }