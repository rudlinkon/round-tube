# Rules for the release build, which leaves out the code it finds no use of.

# Names stay as they are in the source, so an error report can be read.
-dontobfuscate

# NewPipeExtractor loads the words for "3 days ago" in each language by class name.
-keep class org.schabi.newpipe.extractor.timeago.patterns.** { *; }

# Rhino runs YouTube's player script for the extractor. It finds its own classes by reflection.
-keep class org.mozilla.javascript.** { *; }
-keep class org.mozilla.classfile.ClassFileWriter

# Parts of Rhino are for desktop Java and refer to classes Android does not have. They are not used here.
-dontwarn java.beans.**
-dontwarn javax.script.**
-dontwarn jdk.dynalink.**
