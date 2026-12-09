plugins {
    id("com.android.application") version "8.10.1" apply false
    id("org.jetbrains.kotlin.android") version "2.1.21" apply false
}

// Optional: keep build output outside a synced folder (set INBOX_BUILD_DIR).
System.getenv("INBOX_BUILD_DIR")?.let { out ->
    allprojects { layout.buildDirectory.set(file("$out/${project.name}")) }
}
