# GeckoView ships its own consumer rules. Its bundled YAML parser (debug configuration) refers to
# java.beans, which Android does not have.
-dontwarn java.beans.**
