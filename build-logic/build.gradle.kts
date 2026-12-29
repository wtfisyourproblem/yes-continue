allprojects {
    layout.buildDirectory.set(
        rootProject.layout.projectDirectory.dir(
            "../.build/build-logic/" + project.path.replace(':', '/').trim('/').ifEmpty { "root" },
        ),
    )
}
