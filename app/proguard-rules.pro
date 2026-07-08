# mp4parser resolves ISO box implementations from class names stored in
# isoparser2-default.properties. Keep those names stable under R8.
-keep class org.mp4parser.** { *; }
-dontwarn org.mp4parser.**

-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*
