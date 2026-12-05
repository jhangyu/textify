plugins {
    id("com.android.application") version "8.13.2" apply false
    id("org.jetbrains.kotlin.android") version "2.3.21" apply false
}

// Disk hygiene: after every build (success or failure) delete everything in the build folders except what is read
// afterwards: APKs/mapping (outputs), test reports/results (scripts/run_tests.py), and ci.py's build/ci-dist.
// Cost: the next build cannot reuse incremental outputs. -Ptextify.keepBuild skips it (run_tests.py SETUP compile
// must survive into the timed test run).
abstract class BuildDirCleanup : FlowAction<BuildDirCleanup.Params> {
    interface Params : FlowParameters {
        @get:Input val buildDirs: ListProperty<String>
        @get:Input val keep: SetProperty<String>
    }

    override fun execute(parameters: Params) {
        for (dir in parameters.buildDirs.get().map(::File).filter(File::isDirectory)) {
            dir.listFiles()!!.filter { it.name !in parameters.keep.get() }.forEach {
                check(it.deleteRecursively()) { "expected to delete ${it}, could not" }
            }
        }
    }
}

interface FlowServices {
    @get:Inject val flowScope: FlowScope
}

if (!providers.gradleProperty("textify.keepBuild").isPresent) objects.newInstance<FlowServices>().flowScope.always(BuildDirCleanup::class) {
    parameters.buildDirs.set(listOf(layout.buildDirectory.get().asFile.path, file("app/build").path))
    parameters.keep.set(setOf("outputs", "reports", "test-results", "ci-dist"))
}
