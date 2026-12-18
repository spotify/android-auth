/*
 * Copyright (c) 2015-2016 Spotify AB
 *
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */

import java.util.Properties
import java.io.FileInputStream

plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.plugin.parcelize")
    id("checkstyle")
    id("maven-publish")
    id("signing")
    id("org.jetbrains.dokka")
}

group = "com.spotify.android"
version = "5.0.0"

val archivesBaseName = "auth"

// Dokka generates one publication per build; per-flavor javadoc is selected
// with -PdokkaFlavor=auth (default) or -PdokkaFlavor=store.
val dokkaFlavor = providers.gradleProperty("dokkaFlavor").orElse("auth")

android {
    compileSdk = 37
    buildToolsVersion = "37.0.0"

    buildFeatures {
        buildConfig = true
    }

    defaultConfig {
        minSdk = 21
        buildConfigField("String", "LIB_VERSION_NAME", "\"${project.version}\"")

        // AGP 9 defaults the published AAR's minCompileSdk to this library's
        // compileSdk, which would force every consumer onto compileSdk 37.
        // Keep the metadata equivalent to what AGP 8 published (minSdk).
        aarMetadata {
            minCompileSdk = 21
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }

    @Suppress("UnstableApiUsage")
    flavorDimensions += "auth"
    productFlavors {
        create("store") {
            dimension = "auth"
        }
        create("auth") {
            dimension = "auth"
            isDefault = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }

    lint {
        lintConfig = file("${project.rootDir}/config/lint.xml")
        quiet = false
        warningsAsErrors = false
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }

    // AGP 9 only creates software components for variants declared here.
    publishing {
        singleVariant("authRelease")
        singleVariant("storeRelease")
    }

    namespace = "com.spotify.sdk.android.auth"
}

dokka {
    dokkaPublications.html {
        outputDirectory.set(
            rootProject.file(if (dokkaFlavor.get() == "store") "docs-store" else "docs")
        )
        failOnWarning.set(false)
    }
    // Document only the selected flavor's release variant (main + flavor sources).
    dokkaSourceSets.configureEach {
        suppress.set(name != "${dokkaFlavor.get()}Release")
    }
}

val kotlinVersion = rootProject.extra["kotlin_version"] as String

dependencies {
    implementation("androidx.browser:browser:1.5.0")
    api("org.jetbrains.kotlin:kotlin-stdlib:$kotlinVersion")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.mockito:mockito-core:2.28.2")
    testImplementation("org.robolectric:robolectric:4.18")
}

/*
    Static analysis section
    run: ./gradlew auth-lib:checkstyle auth-lib:findbugs
 */

tasks.register<Checkstyle>("checkstyle") {
    configFile = file("${project.rootDir}/config/checkstyle.xml")
    source("src")
    include("**/*.java")
    exclude("**/gen/**")
    exclude("**/*.kt")
    classpath = files()
}

val isReleaseVersion = !version.toString().endsWith("SNAPSHOT")

signing {
    sign(publishing.publications)
}

extra["ossrhUsername"] = ""
extra["ossrhPassword"] = ""

fun getSigningVariables() {
    // Try to fetch the values from local.properties, otherwise look in the environment variables
    // More info here: https://central.sonatype.org/publish/requirements/gpg/
    val secretPropsFile = project.rootProject.file("local.properties")
    if (secretPropsFile.exists()) {
        val p = Properties()
        FileInputStream(secretPropsFile).use { p.load(it) }
        p.forEach { name, value ->
            extra[name.toString()] = value
        }
    } else {
        extra["ossrhUsername"] = System.getenv("OSSRH_USERNAME") ?: ""
        extra["ossrhPassword"] = System.getenv("OSSRH_PASSWORD") ?: ""
    }
}

/*
 * Publishing is done through ossrh and can onky be done by people with access.
 * reach out to the foss channel to get access.
 * https://central.sonatype.org/publish/publish-portal-ossrh-staging-api/
 *
 * The javadoc jars are flavor-specific: build/publish each flavor in its own
 * invocation, e.g. ./gradlew publishAuthReleasePublication... -PdokkaFlavor=auth
 */
afterEvaluate {
    publishing {
        repositories {
            maven {
                getSigningVariables()

                name = "ossrh-staging-api"
                url = uri("https://ossrh-staging-api.central.sonatype.com/service/local/staging/deploy/maven2/")
                credentials {
                    username = extra["ossrhUsername"].toString()
                    password = extra["ossrhPassword"].toString()
                }
            }
        }

        publications {
            listOf("auth", "store").forEach { flavor ->
                val flavored = flavor != "auth"
                val variantName = flavor + "Release"
                val javaDocDir = if (flavored) rootProject.file("docs-store") else rootProject.file("docs")

                val dokkaJarTaskName = "${variantName}DokkaJar"
                val dokkaJar = tasks.register<Jar>(dokkaJarTaskName) {
                    dependsOn("dokkaGeneratePublicationHtml")
                    archiveAppendix.set(flavor)
                    archiveClassifier.set("javadoc")
                    from(javaDocDir)
                    // Fail loudly instead of silently shipping the other flavor's javadoc.
                    inputs.property("dokkaFlavor", dokkaFlavor)
                    doFirst {
                        val selected = dokkaFlavor.get()
                        if (selected != flavor) {
                            throw GradleException(
                                "Javadoc jar for flavor '$flavor' requires -PdokkaFlavor=$flavor, but '$selected' is selected."
                            )
                        }
                    }
                }

                create<MavenPublication>(variantName) {
                    from(components[variantName])
                    val suffix = if (flavored) "-$flavor" else ""
                    artifact(dokkaJar)
                    groupId = project.group.toString()
                    version = project.version.toString()
                    artifactId = archivesBaseName + suffix

                    pom {
                        name.set(project.group.toString() + ":" + archivesBaseName + suffix)
                        val descriptionSuffix = if (flavor == "store") {
                            " with the Play Store Fallback"
                        } else {
                            ""
                        }
                        description.set("Spotify authorization library for Android$descriptionSuffix")
                        configurePom()
                    }
                }
            }
        }
    }
}

fun MavenPom.configurePom() {
    packaging = "aar"
    url.set("https://github.com/spotify/android-auth")

    licenses {
        license {
            name.set("The Apache Software License, Version 2.0")
            url.set("http://www.apache.org/licenses/LICENSE-2.0.txt")
        }
    }

    scm {
        connection.set("scm:git:https://github.com/spotify/android-auth.git")
        developerConnection.set("scm:git:git@github.com:spotify/android-auth.git")
        url.set("https://github.com/spotify/android-auth")
    }

    developers {
        developer {
            id.set("erikg")
            name.set("Erik Ghonyan")
            email.set("erikg@spotify.com")
        }
    }
}
