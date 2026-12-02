# NewPipeExtractor & Rhino JS engine
-keep class org.schabi.newpipe.extractor.** { *; }
-keep class org.mozilla.javascript.** { *; }
-dontwarn org.schabi.newpipe.extractor.**
-dontwarn org.mozilla.javascript.**
-dontwarn org.mozilla.classfile.**
-dontwarn com.grack.nanojson.**
-dontwarn org.jsoup.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn javax.naming.**
-dontwarn java.lang.invoke.**

# Metrolist InnerTubeX, QuackJS, Ktor & kotlinx.serialization
-keep class com.metrolist.innertubex.** { *; }
-keep class com.metrolist.quackjs.** { *; }
-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class com.metrolist.innertubex.**$$serializer { *; }
-keepclassmembers class com.metrolist.innertubex.** { *** Companion; }
-keepclasseswithmembers class com.metrolist.innertubex.** { kotlinx.serialization.KSerializer serializer(...); }
-dontwarn io.ktor.**
-dontwarn kotlinx.serialization.**
-dontwarn com.metrolist.innertubex.**
-dontwarn com.metrolist.quackjs.**
