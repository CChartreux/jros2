import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties

plugins {
   kotlin("jvm") version "2.2.20"
   id("java-library")
   id("maven-publish")
}

// Same version as jros2
val parentProperties = Properties()
file("../gradle.properties").inputStream().use { parentProperties.load(it) }

group = "us.ihmc"
version = parentProperties.getProperty("version")

repositories {
   mavenCentral()
}

dependencies {
   testImplementation(kotlin("test"))
}

java {
   sourceCompatibility = JavaVersion.VERSION_17
   targetCompatibility = JavaVersion.VERSION_17
   withSourcesJar()
}

kotlin {
   compilerOptions {
      jvmTarget.set(JvmTarget.JVM_17)
   }
}

tasks.test {
   useJUnitPlatform()
}

publishing {
   publications {
      create<MavenPublication>("maven") {
         from(components["java"])
      }
   }
}
