# kmp-dedup stories

## The expect and the actual

The agent wants to know how `Dispatchers.IO` is implemented on the JVM. It searches the view for `Dispatchers`. It gets the `expect` declaration once, from the common artifact's tree, and the JVM `actual` once, from the `-jvm` artifact's tree. It doesn't get a second copy of every common file under the JVM artifact. Where the JVM artifact has its own version of a common file name, the file appears as `….jvm.kt`, so the two are told apart at a glance.
