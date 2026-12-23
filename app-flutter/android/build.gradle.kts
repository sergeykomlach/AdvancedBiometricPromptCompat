apply(from = file("../../app/src/mobile/profile.gradle"))
apply(from = file("../../app/src/mobile/repositories.gradle"))
val output = layout.projectDirectory.dir("../build")
layout.buildDirectory.set(output)
subprojects {
    layout.buildDirectory.set(output.dir(name))
}
// Configure every output first. Evaluating :app resolves the AGP ProGuard file path.
subprojects {
    evaluationDependsOn(":app")
}
