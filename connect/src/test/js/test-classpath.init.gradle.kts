// Tells check-phone-page.js and .github/workflows/home-server.yml how to start a program from the tests of :connect.
allprojects {
    if (path == ":connect") {
        afterEvaluate {
            val classpath = the<SourceSetContainer>()["test"].runtimeClasspath
            tasks.register("printTestClasspath") {
                dependsOn(classpath)
                doLast { println(classpath.asPath) }
            }
        }
    }
}
