plugins {
    java
    id("xyz.jpenilla.run-paper") version "3.1.0"
}

group = "cz.mmartis"
version = "0.1.0"

val mcVersion = "26.3"

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
    maven("https://repo.extendedclip.com/releases/") {
        content { includeGroup("me.clip") } // PlaceholderAPI only
    }
}

dependencies {
    val paperApi = "io.papermc.paper:paper-api:26.3.build.252-stable"
    compileOnly(paperApi)
    testImplementation(paperApi)

    val placeholderApi = "me.clip:placeholderapi:2.12.3"
    compileOnly(placeholderApi)
    testImplementation(placeholderApi)

    // Paper 26.3 bundles these drivers at runtime; tests use the same versions.
    testImplementation("org.xerial:sqlite-jdbc:3.49.1.0")
    testImplementation("com.mysql:mysql-connector-j:9.2.0")

    // The server downloads HikariCP through `libraries:` in plugin.yml; keep both versions the same.
    val hikari = "com.zaxxer:HikariCP:7.1.0"
    compileOnly(hikari)
    testImplementation(hikari)

    testImplementation("org.mockbukkit.mockbukkit:mockbukkit-v26.3:4.120.0")
    testImplementation(platform("org.junit:junit-bom:5.13.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

java {
    toolchain.languageVersion = JavaLanguageVersion.of(25)
}

tasks {
    processResources {
        val props = mapOf("version" to version)
        inputs.properties(props)
        filesMatching("plugin.yml") { expand(props) }
    }
    test {
        useJUnitPlatform()
    }
    runServer {
        minecraftVersion(mcVersion)
        jvmArgs("-Xmx1G")
        // Test switch: `runServer -PnoPapi` starts without PlaceholderAPI (the plugin must run without it).
        downloadPlugins {
            modrinth("luckperms", "v5.5.71-bukkit")
            if (!project.hasProperty("noPapi")) modrinth("placeholderapi", "2.12.3")
        }
    }
}
