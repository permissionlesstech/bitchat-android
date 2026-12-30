package com.bitchat.android.architecture

import java.io.File

/** Where the architecture tests find the sources of the project. */
internal object ProjectFiles {

    val root: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").isFile }

    /** Folders of all Gradle modules, such as `core/mesh`, as the settings include them. */
    val modules: List<String> = Regex("""include\("([^"]+)"\)""")
        .findAll(File(root, "settings.gradle.kts").readText())
        .map { it.groupValues[1].removePrefix(":").replace(':', '/') }
        .toList()
}
